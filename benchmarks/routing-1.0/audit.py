"""Rebuild the matched comparison without a key, network, SDK or any new attempts."""
import argparse
from collections import defaultdict
import csv
from decimal import Decimal
import gzip
import io
import json
from pathlib import Path
import tempfile

import delta
from delta import release, report

PLAN = "b5a0b266f776029a6dbb45c5bbe9fa0c751b27fc99c16632affea61105057f4e"
DEST = delta.HERE / "evidence"


def totals(cases):
    return dict(attempts=len(cases), passed=sum(c["passed"] for c in cases),
                costUSD=str(sum(c["metrics"]["cost"] for c in cases)))


def safe(raw):
    if any(s in raw for s in (b"Bearer ", b"sk-or-", b"/Users/", b'"accountUsage"', b'"prompt"', b'"answer"',
                              b'"history"', b'"files"', b'"before": "', b'"apiKey"', b"Authorization:")):
        raise ValueError("Unexpected private content")
    return raw


def export(folder):
    live = folder / "live"
    def read(file):
        return json.loads((live / file).read_bytes())
    done = read("done.json")
    start, end = read("started.json"), read("end.json")
    meter = dict(start=start["at"], end=end["at"], costUSD=done["costUSD"],
                 keyDeltaUSD=str(Decimal(end["accountUsage"]) - Decimal(start["accountUsage"])))
    meter["settlement"] = read("meter-check.json")
    files = {"plan": (folder / "plan.json").read_bytes()}
    for n in delta.BLOCKS:
        files[f"{n:02}"] = (live / f"{n:02}.json").read_bytes()
    for raw in files.values():
        safe(raw)
    DEST.mkdir()
    release.save(DEST / "meter.json", meter)
    for name, raw in files.items():
        (DEST / (name + ".json.gz")).write_bytes(gzip.compress(raw, mtime=0))


def comparison():
    def unpack(name):
        return safe(gzip.decompress((DEST / (name + ".json.gz")).read_bytes()))
    manifest = unpack("plan")
    plan = json.loads(manifest)
    lock, old = delta.baseline()
    if (release.sha(manifest) != PLAN or plan["baseSummary"] != delta.SUMMARY or plan["tools"] != delta.tools()
            or plan["selected"] != delta.schedule(old, plan["before"], plan["after"])
            or plan["maxUSD"] != str(delta.LIMIT) or lock["tasks"] != release.inventory()):
        raise ValueError("Unrecognized plan or inputs")
    arms = {k: defaultdict(list) for k in ("fixed", "oldAuto", "newAuto")}
    regress = {k: [] for k in arms}
    changed = {k: [] for k in arms}
    reused, measured, hashes = [], [], {}
    ledger = io.StringIO()
    writer = csv.writer(ledger, lineterminator="\n")
    writer.writerow(["suite", "id", "trial", "newSource", "kind", "risk", "model", "effort", "upgrade",
                     "fixedPass", "oldPass", "newPass", "fixedUSD", "oldUSD", "newUSD"])
    spent = Decimal(0)
    for n, block in old.items():
        raw = unpack(f"{n:02}")
        hashes[str(n)] = release.sha(raw)
        selected = plan["selected"][str(n)]
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "block.json"
            path.write_bytes(raw)
            fresh = delta.validate(path, block, selected, plan, release.remaining(delta.LIMIT, spent), True)
        spent += fresh["knownSpend"]
        fixed, prior, new = ({c["id"]: c for c in group["cases"]} for group in block["runs"] + fresh["runs"])
        for k in block["planned"]:
            after = new[k] if k in selected else prior[k]
            (measured if k in selected else reused).append(after)
            key = delta.scope(block) + "/" + k
            delta.receipt(after["metrics"], plan["after"][key], release.MODELS)
            cases = fixed[k], prior[k], after
            for label, case in zip(arms, cases):
                if block.get("split"):
                    arms[label][k].append(case)
                else:
                    regress[label].append(case)
                if k in selected:
                    changed[label].append(case)
            m = after["metrics"]
            writer.writerow([delta.scope(block), k, block["comparisonTrial"], "live" if k in selected else "historical",
                             m["kind"], m["risk"], m["traces"][0]["model"], m["traces"][0]["effort"],
                             next((t["model"] for t in m["traces"] if t.get("upgrade")), ""),
                             *(int(c["passed"]) for c in cases), *(c["metrics"]["cost"] for c in cases)])
    meter = json.loads(safe((DEST / "meter.json").read_bytes()))
    latest = meter["settlement"]
    if Decimal(latest["keyDeltaUSD"]) - spent != Decimal(latest["differenceUSD"]):
        raise ValueError("Account reconciliation mismatch")
    if (spent != Decimal(meter["costUSD"]) or len(measured) != plan["attempts"] or len(measured) + len(reused) != 280
            or sum(c["metrics"]["rounds"] for c in measured) > plan["maxRequests"]):
        raise ValueError("Attempt or cost mismatch")
    tasks = {t["id"]: t for t in lock["tasks"]["release"]}
    result = {k: report.summarize(v, tasks) for k, v in arms.items()}
    result["newAuto"]["reusedRequests"] = sum(c["metrics"]["rounds"] for c in reused if c["id"] in tasks)
    contrasts = {k: report.changes(arms[k], arms["newAuto"], tasks) |
                 report.gate(result[k], result["newAuto"], auto=True) for k in ("fixed", "oldAuto")}
    return dict(plan=PLAN, blocks=hashes, provider=meter,
                meterDifferenceUSD=latest["differenceUSD"],
                incremental=totals(measured) | report.measurements(measured),
                reuse=totals(reused), changed={k: totals(v) for k, v in changed.items()},
                regression={k: totals(v) for k, v in regress.items()}, repeated=result, contrasts=contrasts), ledger.getvalue()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--export", type=Path, help="Local completed campaign; excludes absolute key usage")
    folder = parser.parse_args().export
    if folder:
        export(folder)
    summary, ledger = comparison()
    if folder:
        release.save(DEST / "summary.json", summary)
        (DEST / "paired.csv").write_text(ledger)
    if (json.loads((DEST / "summary.json").read_bytes()) != json.loads(json.dumps(summary))
            or (DEST / "paired.csv").read_text() != ledger):
        raise ValueError("Derived files are inconsistent with raw receipts")
    print("OK", summary["incremental"]["attempts"], "new +", summary["reuse"]["attempts"],
          "historical. Incremental USD", summary["incremental"]["costUSD"])
