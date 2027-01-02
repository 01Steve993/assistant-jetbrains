"""Compare serial isolated IDE runs with the exact before/after JARs."""
import argparse
import hashlib
import json
import re
from pathlib import Path
from zipfile import ZipFile


def samples(root, key, minimum):
    header, *rows = (root / f"{key}.csv").read_text().splitlines()
    data = [int(v) for v in rows]
    if header != "us" or len(data) < minimum or min(data) < 0:
        raise ValueError(f"{root.name} invalid {key} samples")
    values = sorted(data)
    return {"n": len(values), "median_us": values[(len(values) - 1) // 2],
            "p95_us": values[(95 * len(values) - 1) // 100], "max_us": values[-1],
            "samples_us": data}


def series(archive, roots):
    with ZipFile(archive) as dist:
        expected = dist.read("Assistant/lib/assistant.jar")
    runs = {}
    for root in roots:
        if (root / "plugins/Assistant/lib/assistant.jar").read_bytes() != expected:
            raise ValueError(f"{root.name} different plugin JAR")
        text = (root / "result.txt").read_text()
        ide = re.match(r"IDE ((AI|IU|PY)-\S+)", text)
        workload = re.search(r"reply_chars=(\d+) paused_at=(\d+) followed_again=true", text)
        stats = re.search(r"cache_calls=(\d+) stale_emissions=(\d+) cancelled=(\d+) burst_calls=(\d+)", text)
        if not (ide and workload and stats and int(workload[2]) > 0 and text.endswith("OK\n")):
            raise ValueError(f"{root.name} missing or failed run")
        code = ide[2]
        if code in runs:
            raise ValueError(f"{root.name} duplicate {code}")
        row = runs[code] = {"build": ide[1], "run": root.name, "chars": int(workload[1]),
                             "cache_calls": int(stats[1]), "stale": int(stats[2]),
                             "cancelled": int(stats[3]), "burst_calls": int(stats[4])}
        for key, count in (("typed_prepare", 100), ("typed_total", 100), ("reuse", 30),
                           ("reply_render", 100), ("event_wait", 100), ("first_line", 30)):
            row[key] = samples(root, key, count)
        ranking = json.loads((root / "retrieval.json").read_text())
        fields = {"symbolRank", "memberRank", "symbolUs", "memberUs", "symbolChars", "matchedBodyChars", "heapMiB"}
        if not isinstance(ranking, list) or len(ranking) != 16 or any(
                not isinstance(item, dict) or set(item) != fields or any(
                    type(v) is not int or v < 0 or (k.endswith("Rank") and v > 5)
                    for k, v in item.items()) for item in ranking):
            raise ValueError(f"{root.name} invalid ranking data")
        row["retrieval"] = ranking
    if set(runs) != {"AI", "IU", "PY"}:
        raise ValueError("Require Android Studio, IDEA and PyCharm")
    return {"plugin_jar_sha256": hashlib.sha256(expected).hexdigest(), "runs": runs}


def compare(before, after):
    failures = []
    for code, row in after["runs"].items():
        old = before["runs"][code]
        if row["build"] != old["build"] or row["chars"] != old["chars"] or any(
                row[k]["n"] != old[k]["n"] for k in ("typed_prepare", "typed_total", "reuse", "reply_render")):
            raise ValueError(f"{code} different build or workload")
        if row["cache_calls"] or row["stale"] or row["burst_calls"] != 1:
            failures.append(f"{code} incorrect reuse or cancellation")
        for key in ("symbolRank", "memberRank"):
            if any(r[key] == 0 for r in row["retrieval"]):
                failures.append(f"{code} {key} outside top five")
        if row["typed_prepare"]["p95_us"] > old["typed_prepare"]["p95_us"]:
            failures.append(f"{code} slower P95 preparation")
        if row["first_line"]["p95_us"] > old["first_line"]["p95_us"] * 0.8:
            failures.append(f"{code} first usable line P95 improvement below 20%")
        if row["event_wait"]["p95_us"] > 50_000 or max(
                row["event_wait"]["max_us"], row["reply_render"]["max_us"]) > 200_000:
            failures.append(f"{code} inspect UI stall")
    return failures


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for side in ("before", "after"):
        parser.add_argument("--" + side, type=Path, required=True, nargs=4, metavar=("ZIP", "AS", "IDEA", "PY"))
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    old = series(args.before[0], args.before[1:])
    new = series(args.after[0], args.after[1:])
    issues = compare(old, new)
    args.output.write_text(json.dumps({"before": old, "after": new, "review": issues}, indent=2) + "\n")
    for code in sorted(new["runs"]):
        a, b = old["runs"][code], new["runs"][code]
        print(code, "P95 ms", " · ".join(f"{key} {a[key]['p95_us']/1000:g} → {b[key]['p95_us']/1000:g}"
              for key in ("typed_prepare", "typed_total", "reuse", "reply_render", "event_wait", "first_line")))
    if issues:
        raise SystemExit(", ".join(issues))
