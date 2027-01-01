"""Offline audit of closed trials. Replays no model and executes no generated code."""
from collections import Counter, defaultdict
import csv
from decimal import Decimal
import gzip
import json
from pathlib import Path
from random import Random
import sys

folder = Path(__file__).resolve().parent
sys.path[:0] = [str(folder.parents[1] / d) for d in ("scripts", "tests/eval")]
from paired_report import reconstruct, check_timing
import routing_suite

arms = ("keep", "immediate", "delayed")


def read(name):
    return json.loads(gzip.decompress((folder / (name + ".json.gz")).read_bytes()), parse_float=Decimal)


def verify(report):
    lock = read("freeze")
    previous, routes = (lock.pop(k) for k in ("oldPlugin", "routes"))
    assert previous != lock["pluginSha256"]
    assert all(report[k] == value for k, value in lock.items())
    assert report["knownSpend"] <= report["budget"] <= Decimal("6.346")
    bank = {k: v for k, v in routing_suite.cases.items() if v["split"] == "paired"}
    assert report["split"] == "paired" and set(report["planned"]) == set(bank)
    for version, decisions in routes.items():
        assert decisions.keys() == bank.keys()
        print(version, "correct by language", Counter(t["language"] for k, t in bank.items()
                                                      if decisions[k]["kind"] == t["group"]))
    for run in report["runs"]:
        for row in run["cases"]:
            key = row["id"]
            assert all(row[k] == bank[key][k] for k in ("language", "group", "family", "risk"))
            plan = routes["new"][key]
            m = row["metrics"]
            assert (m["risk"], m["kind"]) == (plan["risk"], plan["kind"])
            target = plan["first"]
            for t in m["traces"]:
                if "upgrade" in t:
                    target = plan["upgrades"][t["upgrade"]]
                assert (t["model"], t["effort"]) == (target["model"], target["effort"])
            if row["proof"].get("first"):
                assert failure(row) in plan["upgrades"]
    return reconstruct(report)


def failure(row):
    return row["metrics"]["traces"][row["proof"]["first"] - 1]["issue"]


def dollars(row, suffix):
    if not suffix:
        return row["metrics"]["cost"]
    return sum(t["charge"]["amount"] for t in row["metrics"]["traces"][row["proof"]["first"]:])


def write(filename, rows):
    if rows and "--csv" in sys.argv:
        with (folder / filename).open("w", encoding="utf-8-sig", newline="") as f:
            writer = csv.DictWriter(f, rows[0].keys(), lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)


def stats(label, groups, suffix):
    result = []
    for arm in arms:
        totals = [sum(r[arm]["passed"] for r in group) for group in groups]
        rows = [r[arm] for group in groups for r in group]
        total = sum(dollars(r, suffix) for r in rows)
        successes = sum(totals)
        passed = sum(x == len(group) for x, group in zip(totals, groups))
        changed = [c for c in rows if c["proof"].get("first") and check_timing(arm, c)]
        data = dict(sample=label, arm=arm, n=len(rows), success=successes, units=len(groups), stable=passed,
                    unstable=len(groups)-passed-totals.count(0), allFailed=totals.count(0),
                    switches=len(changed), passedSwitches=sum(c["passed"] for c in changed),
                    usd=total, perPass=round(total/successes, 10) if successes else None)
        result.append(data)
        print(" ".join(str(v) for v in data.values()))
    return result


def paired(rows, suffix, a, b):
    # Each resampled item carries all its independent starts and continuations.
    tasks = defaultdict(Counter)
    for pair in rows:
        t = tasks[pair[a]["id"]]
        t["n"] += 1
        t["d"] += int(pair[b]["passed"]) - int(pair[a]["passed"])
        for arm in (a, b):
            t[arm] += float(dollars(pair[arm], suffix))
    order = [(t["d"], t["n"], t[b], t[a]) for _, t in sorted(tasks.items())]
    rng = Random(53)
    deltas, ratios = [], []
    for _ in range(10000):
        d, n, x, y = map(sum, zip(*rng.choices(order, k=len(order))))
        deltas.append(d * 100 / n)
        ratios.append((x / y - 1) * 100)
    def interval(xs):
        xs.sort()
        return round(xs[249], 2), round(xs[9749], 2)
    wins = sum(r[b]["passed"] and not r[a]["passed"] for r in rows)
    losses = sum(r[a]["passed"] and not r[b]["passed"] for r in rows)
    print(b, "vs", a, "wins/losses", wins, losses, "pp", interval(deltas), "spend %", interval(ratios))


def detail(pair, suffix):
    d = pair["delayed"]
    t = d["trial"] - 1
    first = d["proof"].get("first")
    row = dict(task=d["id"], language=d["language"], family=d["group"], start=t % 6 + 1, continuation=t // 6 + 1,
               first=first, issue=failure(d) if first else "", fingerprint=d["proof"]["digests"][first-1] if first else "")
    for arm in arms:
        case = pair[arm]
        row[arm+"Pass"] = case["passed"]
        row[arm+"Reason"] = case.get("reason", "")
        row[arm+"USD"] = dollars(case, suffix)
        changed = check_timing(arm, case) if first else None
        row[arm+"SwitchAt"] = changed + 1 if changed else None
    return row


def main():
    if not __debug__:
        sys.exit("Enable assertions for audit.")
    report = read("live")
    full, incidents, requests = verify(report)
    groups = defaultdict(list)
    for row in full:
        groups[row["keep"]["id"]].append(row)
    print("billed", requests, report["knownSpend"], "first failures", len(incidents),
          "tasks", len({g[0]["keep"]["id"] for g in incidents}))
    print("sample arm n successes units stable unstable allFail switches passAfterSwitch USD cost/pass")
    summary = stats("all", list(groups.values()), False)
    write("tasks.csv", [detail(r, False) for r in full])
    matched = [row for group in incidents for row in group]
    if matched:
        summary += stats("afterFailure", incidents, True)
        for issue in sorted({failure(r["keep"]) for r in matched}):
            subset = [g for g in incidents if failure(g[0]["keep"]) == issue]
            summary += stats(issue, subset, True)
        write("continuations.csv", [detail(r, True) for r in matched])
    write("summary.csv", summary)
    for label, rows in (("primary", full), ("same failure", matched)):
        if rows:
            print(label)
            for a, b in (("keep", "immediate"), ("keep", "delayed"), ("immediate", "delayed")):
                paired(rows, rows is matched, a, b)
    changed = [r for r in matched if check_timing("delayed", r["delayed"])]
    if changed:
        print("After repeated failure", len(changed), "wins by keep/delayed",
              Counter((r["keep"]["passed"], r["delayed"]["passed"]) for r in changed))
        for arm in ("keep", "delayed"):
            print(arm, "second correction USD", sum(
                t["charge"]["amount"] for r in changed for t in
                r[arm]["metrics"]["traces"][check_timing("delayed", r["delayed"]):]))


if __name__ == "__main__":
    main()
