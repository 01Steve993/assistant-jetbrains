"""Recheck changed Auto decisions once, retaining the original workspaces, grading and budget probe."""
import argparse
from collections import Counter
from contextlib import ExitStack
from decimal import Decimal
import gzip
import json
import os
from pathlib import Path
import sys
import tempfile

from replay import replay, release
import eval as runner
import release_report as report
import routing_report

HERE = Path(__file__).parent
PREVIOUS = HERE.parent / "release-1.0/live"
SUMMARY = "e1fe7b6b6395f5e8118d6e9f450ef055a5a176d2146ce72c8e9e2157e15c74be"
LIMIT = Decimal("2.88")
DIST = Path("build/route1/dist")
ZIP = DIST / "codetwill-1.0.0.zip"
ROLLBACK = Path("build/v1/dist/rollback-0.6.0-6e53423.zip")
BLOCKS = [i for i, b in enumerate(release.schedule()) if b["build"] == "new"]


def identical(a, b):
    return all(a[k] == b[k] for k in ("first", "kind", "risk", "upgrades"))


def select(full, skip):
    skip_set = set(skip)
    if len(skip_set) != len(skip) or not skip_set <= set(full):
        raise ValueError("Invalid exclusions")
    return [k for k in full if k not in skip_set]


def receipt(m, decision, models):
    if not m.get("routed") or not m.get("traces") or any(m[k] != decision[k] for k in ("kind", "risk")):
        raise ValueError("Unexpected route")
    routing_report.validate_route(dict(strategy="adaptive"), m, models)
    target = decision["first"]
    amount = Decimal(0)
    issues = Counter()
    for trace in m["traces"]:
        upgrade = trace.get("upgrade")
        if upgrade:
            if upgrade not in decision["upgrades"] or issues[upgrade] < 2:
                raise ValueError("Unplanned escalation")
            target = decision["upgrades"][upgrade]
        if any(trace[k] != target[k] for k in ("model", "effort")):
            raise ValueError("Unexpected model or effort")
        charge = trace.get("charge")
        if not charge or charge["source"] != "reported" or charge["currency"] != "USD" or charge["amount"] < 0:
            raise ValueError("Missing provider receipt")
        amount += charge["amount"]
        issues[trace.get("issue")] += 1
    if amount != m.get("cost"):
        raise ValueError("Cost mismatch")
    return amount


def baseline():
    raw = (PREVIOUS / "summary.json").read_bytes()
    manifest = (PREVIOUS / "manifest.json").read_bytes()
    summary = json.loads(raw)
    if release.sha(raw) != SUMMARY or release.sha(manifest) != summary["manifest"]:
        raise ValueError("Historical baseline changed")
    lock = json.loads(manifest)
    rows = {}
    spent = Decimal(0)
    with tempfile.TemporaryDirectory() as folder:
        for i, digest in enumerate(summary["fingerprints"]):
            raw = gzip.decompress((PREVIOUS / f"{i:02}.json.gz").read_bytes())
            if release.sha(raw) != digest:
                raise ValueError("Historical trace changed")
            path = Path(folder) / "block.json"
            path.write_bytes(raw)
            data = report.validate_block(lock, i, path, release.remaining(Decimal(lock["budgetUSD"]), spent))
            spent += data["knownSpend"]
            if i in BLOCKS:
                rows[i] = data
    if list(rows) != BLOCKS or spent != Decimal(summary["costUSD"]):
        raise ValueError("Historical comparison incomplete")
    return lock, rows


def scope(block):
    return block.get("split") or block["suite"]


def schedule(rows, before, after):
    keys = {scope(block) + "/" + k for block in rows.values() for k in block["planned"]}
    if set(before) != keys or set(after) != keys:
        raise ValueError("Incomplete policy replay")
    result = {}
    for n, block in rows.items():
        prefix = scope(block) + "/"
        for c in block["runs"][1]["cases"]:
            receipt(c["metrics"], before[prefix + c["id"]], release.MODELS)
        skip = [k for k in block["planned"] if identical(before[prefix + k], after[prefix + k])]
        result[str(n)] = select(block["planned"], skip)
    return result


def tools():
    return {p.name: release.sha(p.read_bytes()) for p in
            [HERE / k for k in ("delta.py", "replay.py", "replay.sh", "Replay.kt", "verify.sh")]}


def check_environment(lock):
    if (lock["tasks"] != release.inventory() or lock["tools"] != release.tools()
            or lock["environment"] != release.environment()):
        raise ValueError("Original corpus, tools or environment changed")


def prepare(folder, catalog):
    lock, rows = baseline()
    check_environment(lock)
    candidates = release.candidates(catalog, catalog)
    artifact = release.builds(ROLLBACK, ZIP)["new"]
    original = DIST / "measured.zip"
    if (candidates != lock["candidates"] or release.builds(ROLLBACK, original)["new"] != lock["artifacts"]["new"]
            or not artifact["calibrated"]):
        raise ValueError("Incompatible catalog or artifacts")
    before, after = (replay(p, candidates) for p in (original, ZIP))
    plan = schedule(rows, before, after)
    count = sum(map(len, plan.values()))
    record = dict(preparedAt=release.timestamp(), baseSummary=SUMMARY, tools=tools(), artifact=artifact,
                  maxUSD=str(LIMIT), maxRequests=6 * count, attempts=count, selected=plan,
                  before=before, after=after)
    folder.mkdir(parents=True)
    path = folder / "plan.json"
    release.save(path, record)
    print("New", count, "reused", 280 - count, "fixed reused", 280, "sha256", release.sha(path.read_bytes()))


def validate(path, old, selected, plan, allowance, live):
    data, runs, _ = report.compare["read_report"](path)
    common = ("suite", "suiteVersion", "split", "ide", "repeat", "parallel", "comparisonTrial", "maxRounds",
              "currency", "evidenceVersion", "protocol")
    if (any(data.get(k) != old.get(k) for k in common) or data["planned"] != selected
            or data.get("stopReason") or data.get("budget") != allowance
            or data["mode"] != ("live" if live else "offline")
            or any(data[k] != plan["artifact"][k] for k in ("zipSha256", "pluginSha256"))
            or [(r["strategy"], r["model"]) for r in runs] != [("adaptive", "auto-adaptive")]):
        raise ValueError("Run differs from frozen plan")
    if live and any(data[k] != old[k] for k in ("catalog", "backend", "base", "pricingVersion")):
        raise ValueError("Service, candidates or tariff changed")
    spent = Decimal(0)
    for case in runs[0]["cases"]:
        m = case["metrics"]
        if not m["routed"] or not m.get("traces") or case.get("reason") == "timeout" or m["outcome"] in (
                "cancelled", "incomplete", "route_unavailable", "preflight_error"):
            raise ValueError("Missing route or interrupted task")
        if live:
            spent += receipt(m, plan["after"][scope(old) + "/" + case["id"]], release.MODELS)
        if old.get("split"):
            task = release.routing_suite.cases[case["id"]]
            if any(case[k] != task[k] for k in ("group", "language", "risk", "family")):
                raise ValueError("Changed grading strata")
            if case["passed"] and task["mode"] == "ask":
                required = ("citations", "array", "values") if task["group"] == "qa" else ("citations",)
                if (case.get("coveredLines") != sorted(task["citations"])
                        or not all(case["checks"].get(k) is True for k in required)):
                    raise ValueError("Missing answer evidence")
    if data["knownSpend"] > allowance or live and spent != data["knownSpend"]:
        raise ValueError("Budget or sum of receipts incorrect")
    return data


def run_block(n, old, selected, budget, live, root, stack, catalog):
    # Retain all original task files, IDE index, hidden tests, six-round limit and per-request reservations.
    args = ["--compare-auto", "--compare-trial", str(old["comparisonTrial"]), "--suite", old["suite"],
            "--parallel", str(old["parallel"]), "--budget", format(budget, "f")]
    if old.get("split"):
        args += ["--split", old["split"]]
    if live:
        path = root / "catalog.json"
        release.save(path, catalog | dict(ide=old["ide"]))
        args += ["--live", "openrouter", "--model", ",".join(release.MODELS), "--catalog-lock", str(path)]
    else:
        args += ["--replay", "scripted", "--replay", "mirror", "--replay", "alternative"]
    sys.argv = ["scripts/eval.py"] + args
    options = runner.arguments()
    options.strategy = ["adaptive"]
    skip = select(old["planned"], selected)
    (root / "skip.txt").write_text("\n".join("0 1 " + k for k in skip))
    print(f"Block {n:02}: {len(selected)} attempts, {len(skip)} reused, remaining {budget}", flush=True)
    data = runner.run(options, root, stack)
    if data["planned"] != old["planned"]:
        raise ValueError("Workspace differs from reference")
    data["planned"] = selected
    return data


def execute(folder, digest):
    path = folder / "plan.json"
    plan = json.loads(path.read_bytes())
    live = digest is not None
    if live and digest != release.sha(path.read_bytes()):
        raise ValueError("A paid batch requires the verified plan digest")
    if not live:
        os.environ.pop("CODETWILL_EVAL_KEY", None)
    lock, rows = baseline()
    check_environment(lock)
    if (plan["baseSummary"] != SUMMARY or plan["tools"] != tools() or plan["maxUSD"] != str(LIMIT)
            or plan["artifact"] != release.builds(ROLLBACK, ZIP)["new"]
            or plan["artifact"]["zipSha256"] != os.environ["CODETWILL_TEST_SHA"]
            or plan["artifact"]["pluginSha256"] != release.sha(Path(os.environ["CODETWILL_TEST_JAR"]).read_bytes())
            or plan["selected"] != schedule(rows, plan["before"], plan["after"])):
        raise ValueError("Inputs changed since preparation")
    dest = folder / ("live" if live else "offline")
    if live and not (folder / "offline/done.json").exists():
        raise ValueError("Run the offline rehearsal first")
    dest.mkdir()
    release.save(dest / "started.json", dict(at=release.timestamp(), accountUsage=release.account() if live else None))
    spent = Decimal(0)
    counts = Counter()
    try:
        for n, old in rows.items():
            selected = plan["selected"][str(n)]
            if not selected:
                continue
            allowance = release.remaining(LIMIT, spent)
            with ExitStack() as stack:
                root = Path(stack.enter_context(tempfile.TemporaryDirectory(dir=Path.cwd() / "build/eval")))
                data = run_block(n, old, selected, allowance, live, root, stack, lock["candidates"])
            raw = dest / f"{n:02}.json"
            release.save(raw, data)
            if runner.result_status(data) not in (0, 1):
                raise ValueError("Incomplete or unmetered block, stopping")
            checked = validate(raw, old, selected, plan, allowance, live)
            spent += checked["knownSpend"]
            counts.update(m["metrics"]["traces"][0]["model"] for m in checked["runs"][0]["cases"])
            print("Settled", n, sum(counts.values()), "attempts", spent, flush=True)
        if sum(counts.values()) != plan["attempts"]:
            raise ValueError("Missing attempts")
        release.save(dest / "done.json", dict(at=release.timestamp(), costUSD=str(spent), first=counts))
    finally:
        if live:
            release.save(dest / "end.json", dict(at=release.timestamp(), accountUsage=release.account()))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["prepare", "run"])
    parser.add_argument("folder", type=Path)
    parser.add_argument("--catalog", type=Path, default=Path("build/eval/route1-catalog.json"))
    parser.add_argument("--live", help="Reviewed plan SHA256, only for the single paid run")
    options = parser.parse_args()
    if options.action == "prepare":
        prepare(options.folder, options.catalog)
    else:
        execute(options.folder, options.live)
