"""Audit one failure-selected retest with archived receipts. Does not contact a provider."""
from collections import Counter, defaultdict
import csv
from decimal import Decimal
import gzip
import io
import json
from pathlib import Path
import tempfile

import audit
import delta
from delta import release, report

BASE = Path(__file__).parent / "recheck"
PLAN = "5ec0457f0a3ab113f81c8e2ba8a984b82da1d16f6a8bf1f677b4a309cc8c1c93"
METER = "d49723200e2c589c14f2ef0a508629988296e956c6dc6a0b9bc0325a1691e0cc"


def select_failures(records, rows):
    failed = {(r["suite"], r["id"]) for r in records if r["newPass"] == "0"}
    return {str(n): [k for k in block["planned"] if (delta.scope(block), k) in failed]
            for n, block in rows.items()}


def transitions(before, after, keys):
    counts = Counter()
    for k in keys:
        if len(before[k]) != 3 or len(after[k]) != 3:
            raise ValueError("Replace complete three-attempt tasks only")
        counts.update((a["passed"], b["passed"]) for a, b in zip(before[k], after[k]))
    return dict(failedAgain=counts[False, False], recovered=counts[False, True],
                regressed=counts[True, False], passedAgain=counts[True, True])


def read_plan(rows):
    original, ledger = audit.comparison()
    raw = audit.safe((BASE / "plan.json").read_bytes())
    prior = json.loads(gzip.decompress((audit.DEST / "plan.json.gz").read_bytes()))
    plan = json.loads(raw)
    meter = original["provider"]
    charged = max(Decimal(meter["costUSD"]), Decimal(meter["settlement"]["keyDeltaUSD"]))
    if (release.sha(raw) != PLAN or plan["previousPlan"] != audit.PLAN
            or plan["previousLedger"] != release.sha(ledger.encode()) or plan["tools"] != delta.tools()
            or plan["selected"] != select_failures(csv.DictReader(io.StringIO(ledger)), rows)
            or plan["decisions"] != release.sha(json.dumps(prior["after"], sort_keys=True).encode())
            or plan["artifact"]["routingPolicy"] != prior["artifact"]["routingPolicy"]
            or Decimal(plan["maxUSD"]) != release.remaining(delta.LIMIT, charged)):
        raise ValueError("Retest plan does not match the verified previous run")
    return plan | dict(after=prior["after"])


def checked_block(n, block, plan, budget):
    path = BASE / f"{n:02}.json.gz"
    raw = audit.safe(gzip.decompress(path.read_bytes()))
    with tempfile.TemporaryDirectory() as folder:
        temp = Path(folder) / "block.json"
        temp.write_bytes(raw)
        data = delta.validate(temp, block, plan["selected"][str(n)], plan, budget, True)
    for c in data["runs"][0]["cases"]:
        if (block.get("split") and c["passed"] and release.routing_suite.cases[c["id"]]["mode"] == "edit"
                and c.get("checks") != dict(behavior=True, missed=[])):
            raise ValueError("Missing behavior test")
    return data, release.sha(raw)


def summarize(groups, keys):
    return {label: report.group_scores(arm, keys) for label, arm in groups.items()}


def without_discounts(arm, keys, prices):
    cases = [c for k in keys for c in arm[k]]
    metrics = report.measurements(cases)
    total = Decimal(0)
    for c in cases:
        for t in c["metrics"]["traces"]:
            u = t["usage"]
            rates = prices[t["model"]]
            total += Decimal(str(rates["input"])) * u["input"] + Decimal(str(rates["output"])) * u["output"]
    return dict(input=metrics["input"], output=metrics["output"], cached=metrics["cachedInput"],
                requests=metrics["requests"], p95Ms=metrics["latency"]["total"],
                uncachedEstimateUSD=str(total / 1_000_000))


def assessment(groups, tasks, prices):
    high = [k for k, t in tasks.items() if t["risk"] == "high"]
    stats = dict(overall=summarize(groups, tasks), high=summarize(groups, high))
    stats["byTask"] = {kind: summarize(groups, [k for k, t in tasks.items() if t["group"] == kind])
                       for kind in sorted({t["group"] for t in tasks.values()})}
    stats["usage"] = {name: without_discounts(arm, tasks, prices) for name, arm in groups.items()}
    # No historical replies are retained. For sensitivity only, give fixed Kimi every
    # missed retrieval citation, leaving all other results and charges untouched.
    optimistic = [[c["passed"] or (c["group"] == "retrieval" and c["reason"] == "wrong_citations")
                   for c in groups["kimi"][k]] for k in tasks]
    stats["ifKimiCitationsAllPass"] = report.score(optimistic, [None] * (3 * len(tasks)))
    stats["changes"] = transitions(groups["before"], groups["after"], tasks)
    stats["vsKimi"] = report.changes(groups["kimi"], groups["after"], tasks)
    return stats


def compare():
    lock, rows = delta.baseline()
    plan = read_plan(rows)
    budget = Decimal(plan["maxUSD"])
    raw = audit.safe((BASE / "meter.json").read_bytes())
    if release.sha(raw) != METER:
        raise ValueError("Settlement record changed")
    meter = json.loads(raw)
    raw = audit.safe((BASE / "citations.json").read_bytes())
    if release.sha(raw) != meter["citations"]:
        raise ValueError("Citation diagnostics changed")
    citations = json.loads(raw)
    groups = {name: defaultdict(list) for name in ("kimi", "before", "after")}
    regression = {name: [] for name in groups}
    tested, carried, hashes = [], [], {}
    selected = set()
    declaration = Counter()
    out = io.StringIO()
    writer = csv.writer(out, lineterminator="\n")
    writer.writerow(["suite", "id", "trial", "source", "model", "effort", "group",
                     "kimiPass", "beforePass", "afterPass", "kimiUSD", "beforeUSD", "afterUSD",
                     "beforeError", "afterError", "appendedDeclaration", "withoutDeclaration"])
    spent = Decimal(0)
    pause = meter["resumption"]
    if pause["prior"] + pause["pending"] != [n for n in rows if plan["selected"][str(n)]]:
        raise ValueError("Changed restart sequence")
    for n, block in rows.items():
        keys = plan["selected"][str(n)]
        if n == pause["pending"][0]:
            if (set(map(str, pause["prior"])) != set(hashes) or len(tested) != pause["completed"]
                    or Decimal(pause["spentUSD"]) != spent or pause["remaining"] != plan["attempts"] - len(tested)
                    or sum(c["metrics"]["rounds"] for c in tested) != pause["previousRequests"]):
                raise ValueError("Preflight interruption at an unexpected boundary")
        fresh = {}
        if keys:
            chunk, hashes[str(n)] = checked_block(n, block, plan, release.remaining(budget, spent))
            fresh = {c["id"]: c for c in chunk["runs"][0]["cases"]}
            spent += chunk["knownSpend"]
        # audit.comparison verified all original archive hashes, model choices and charges.
        raw = gzip.decompress((audit.DEST / f"{n:02}.json.gz").read_bytes())
        updated = json.loads(raw, parse_float=Decimal)
        fixed, old, latest = ({c["id"]: c for c in r["cases"]} for r in block["runs"] + updated["runs"])
        for k in block["planned"]:
            before = latest.get(k, old[k])
            after = fresh.get(k, before)
            records = fixed[k], before, after
            (tested if k in fresh else carried).append(after)
            for label, c in zip(groups, records):
                if block.get("split"):
                    groups[label][k].append(c)
                else:
                    regression[label].append(c)
            if block.get("split") and k in fresh:
                selected.add(k)
            traces = after["metrics"]["traces"]
            appended = sum(t.get("repairs", {}).get("DECLARATION", 0) for t in traces)
            diag = citations.get(str(n), {}).get(k, {})
            if appended:
                if (appended != 1 or k not in fresh or not diag.get("appendedExpectedDeclaration")
                        or diag.get("gradeWithoutAddition") != "wrong_citations"):
                    raise ValueError("Missing same-response declaration check")
                declaration["applied"] += 1
                declaration["passed"] += int(after["passed"])
            elif "gradeWithoutAddition" in diag:
                raise ValueError("Unexpected repair diagnostic")
            writer.writerow([delta.scope(block), k, block["comparisonTrial"], "live" if k in fresh else "historical",
                             traces[0]["model"], traces[0]["effort"], after["group"],
                             *(int(c["passed"]) for c in records), *(c["metrics"]["cost"] for c in records),
                             before.get("reason", ""), after.get("reason", ""), appended,
                             diag.get("gradeWithoutAddition", "")])

    metrics = report.measurements(tested)
    if (len(tested) != plan["attempts"] or len(carried) + len(tested) != 280
            or metrics["requests"] > plan["maxRequests"] or metrics["requests"] != meter["requests"]
            or metrics["missingUsage"]
            or hashes != meter["blocks"] or spent != Decimal(meter["costUSD"])
            or Decimal(meter["settledKeyDeltaUSD"]) - spent != Decimal(meter["differenceUSD"])
            or max(spent, Decimal(meter["settledKeyDeltaUSD"])) > budget):
        raise ValueError("Counts, usage or costs do not reconcile")
    tasks = {t["id"]: t for t in lock["tasks"]["release"]}
    subset = {k: t for k, t in tasks.items() if k in selected}
    if len(tasks) != 72 or len(subset) != 15:
        raise ValueError("Unexpected repeated task set")
    prices = {r["id"]: r["rates"] for r in lock["candidates"]["catalog"]}
    summary = dict(plan=PLAN, paid=audit.totals(tested) | metrics, carry=audit.totals(carried),
                   declaration=declaration, direct=assessment(groups, subset, prices), mixed=assessment(groups, tasks, prices),
                   regression={k: audit.totals(rows) for k, rows in regression.items()})
    same_model = [k for k in subset if all(
        t["model"] == release.MODELS[0] for c in groups["after"][k] for t in c["metrics"]["traces"])]
    summary["matchedKimi"] = {
        name: report.group_scores(groups[name], same_model) | without_discounts(groups[name], same_model, prices)
        for name in ("kimi", "after")
    }
    for section, target in (("direct", "fixedRepeatedSubset"), ("mixed", "fixedRepeatedFull")):
        scores = summary[section]["overall"]
        if any(scores["kimi"][k] != v for k, v in plan["targets"][target].items()):
            raise ValueError("Fixed comparison changed")
        unit = scores["after"]["costPerSuccess"]
        summary[section]["savingsPerSuccess"] = 1 - unit / scores["kimi"]["costPerSuccess"] if unit is not None else None
    return summary, out.getvalue()


if __name__ == "__main__":
    summary, ledger = compare()
    if (json.loads((BASE / "summary.json").read_bytes()) != json.loads(json.dumps(summary))
            or (BASE / "paired.csv").read_text() != ledger):
        raise ValueError("Published report differs from receipts")
    print("Verified", summary["paid"]["attempts"], "new attempts and", summary["carry"]["attempts"],
          "reused attempts. Incremental USD", summary["paid"]["costUSD"])
