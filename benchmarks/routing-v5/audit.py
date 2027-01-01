"""Offline paired audit. No provider credentials or model requests."""
import csv
import gzip
import json
import sys
from collections import Counter, defaultdict
from decimal import Decimal
from hashlib import sha256
from pathlib import Path
from random import Random

folder = Path(__file__).resolve().parent
sys.path[:0] = [str(folder.parents[1] / path) for path in ("scripts", "tests/eval")]
import routing_report as rr
from routing_suite import cases

versions = {
    "old": "f8ebac24e3af52b23c8fa7290ae13301d172ca5f2fc1afc21ee3d97c1fa6d01d",
    "new": "9a340f259c73c47399a8127db23a37af71292efec40a700fe8e99ebb2c260167",
}
budgets = {"old": "2.65", "new": "2.85", "focus": "2.10"}
frozen = gzip.decompress((folder.parent / "routing-v3/calibration.json.gz").read_bytes())
lock = json.loads(frozen, parse_float=Decimal)["freeze"]
routes = json.loads(gzip.decompress((folder / "routes.json.gz").read_bytes()))
controls = {lock["best"]: "Kimi", "deepseek/deepseek-v4.1-flash-1214": "DeepSeek"}
bank = {key: t for key, t in cases.items() if t["split"] == "challenge"}
focus = {k for k, t in bank.items() if t["group"] == "refactor" or
         (t["group"], t["risk"]) == ("fix", "high")}


def load(name):
    d = json.loads(gzip.decompress((folder / f"{name}.json.gz").read_bytes()), parse_float=Decimal)
    special = name == "focus"
    version = "new" if special else name
    assert d["mode"] == "live" and d["pluginSha256"] == versions[version] and not rr.interruption(d)
    assert d["split"] == ("switches" if special else "challenge")
    assert d["currency"] == "USD" and d["budget"] == Decimal(budgets[name])
    assert d["protocol"] == "1eedf3ef01c2bff06c0f1e16f65a8b311c5b81c9082e36d7879e5cba536d1989"
    assert d["suiteVersion"] == "d113ec83955a81f6b82e93347ab8d80c807ede60989c05b914988a3674521090"
    assert d["evidenceVersion"] == sha256(frozen).hexdigest()
    assert all(d[k] == lock[k] for k in ("ide", "base", "backend", "maxRounds", "catalog"))
    assert d["matrix"] == {k: [v] if k in controls else [] for k, v in lock["selected"].items()}
    assert len(bank) == 72 and len(focus) == 18 and d["repeat"] == (9 if special else 3)
    ids = focus if special else bank.keys()
    assert len(d["planned"]) == len(ids) and set(d["planned"]) == ids
    rr.render(d)  # checks the first-visible boundary, one switch, round budget and reported cost
    arms, charges = {}, []
    expected = {(k, i) for k in ids for i in range(1, d["repeat"] + 1)}
    for run in d["runs"]:
        arm = run["strategy"]
        if arm == "fixed":
            arm = controls[run["model"]]
            assert run["effort"] == lock["selected"][run["model"]]
        rows = run["cases"]
        assert arm not in arms and len(rows) == len(expected)
        assert {(c["id"], c["trial"]) for c in rows} == expected
        arms[arm] = rows
        for c in rows:
            ref = bank[c["id"]]
            assert all(c[k] == ref[k] for k in ("risk", "family", "language", "group"))
            m = c["metrics"]
            assert m["cost"] is not None and c.get("reason") != "pending_tests"
            route = routes[version][c["id"]]
            target = route["first"]
            if arm in ("adaptive", "risk"):
                assert (m["kind"], m["risk"]) == (route["kind"], route["risk"])
            for t in m["traces"]:
                if "upgrade" in t:
                    assert arm == "adaptive"
                    target = route["upgrades"][t["upgrade"]]
                if arm in ("adaptive", "risk"):
                    assert (t["model"], t["effort"]) == (target["model"], target["effort"])
                bill = t["charge"]
                assert bill["currency"] == "USD" and bill["source"] == "reported"
                charges.append(bill["amount"])
    assert set(arms) == ({"risk", "adaptive"} if special else {"risk", "adaptive", "DeepSeek", "Kimi"})
    assert sum(charges) == d["knownSpend"] <= d["budget"]
    print(name, len(charges), "requests, USD", sum(charges))
    return arms, sum(charges)


def switches(rows):
    return [(c, i) for c in rows for i, t in enumerate(c["metrics"]["traces"]) if "upgrade" in t]


def stats(rows, n):
    a = rr.aggregate(rows, n)
    return dict(attempts=len(rows), passed=a["successes"], majority=len(a["majority"]), stable=len(a["stable"]),
                highPassed=a["highSuccesses"], highStable=len(a["highStable"]), costUSD=a["total"],
                costPerPass=round(a["unit"], 10) if a["unit"] else None, p95Ms=a["p95"],
                requests=sum(c["metrics"]["rounds"] for c in rows), upgrades=len(switches(rows)))


def interval(left, right, n):
    """Paired bootstrap on whole tasks, never treat repetitions as independent tasks."""
    def grouped(rows):
        out = defaultdict(list)
        for c in rows:
            out[c["id"]].append(c)
        return {k: (sum(c["passed"] for c in v), float(sum(c["metrics"]["cost"] for c in v)))
                for k, v in out.items()}
    a, b = grouped(left), grouped(right)
    assert a.keys() == b.keys()
    pairs = [(*a[k], *b[k]) for k in sorted(a)]
    rng = Random(53)
    deltas, stable, ratios = [], [], []
    for _ in range(10000):
        sample = rng.choices(pairs, k=len(pairs))
        x, cx, y, cy = map(sum, zip(*sample))
        deltas.append(100 * (y - x) / (len(sample) * n))
        stable.append(sum((j == n) - (i == n) for i, _, j, _ in sample))
        if y:
            ratios.append(100 * cy * x / (cx * y))
    for label, values in (("pass delta pp", deltas), ("stable delta", stable), ("cost/pass ratio %", ratios)):
        values.sort()
        print(f"{label} 95% [{values[249]:.2f}, {values[9749]:.2f}]")


def write(name, rows):
    with (folder / name).open("w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, rows[0].keys(), lineterminator="\n")
        w.writeheader()
        w.writerows(rows)


def main():
    if not __debug__:
        sys.exit("Verification requires assertions.")
    old, a = load("old")
    new, b = load("new")
    extra, c = load("focus")
    print("Total USD", a + b + c)
    assert a + b + c <= Decimal("7.61")
    summary, events, detail = [], [], []
    for side, arms in (("old", old), ("new", new), ("focus", extra)):
        for arm, rows in arms.items():
            summary.append(dict(batch=side, arm=arm, **stats(rows, 9 if side == "focus" else 3)))
            print(side, arm, summary[-1])
        for row, i in switches(arms["adaptive"]):
            turns = row["metrics"]["traces"]
            events.append(dict(batch=side, task=row["id"], trial=row["trial"], issue=turns[i]["upgrade"],
                               first=turns[0]["model"], firstEffort=turns[0]["effort"], switchedAt=i+1,
                               nextModel=turns[i]["model"], nextEffort=turns[i]["effort"],
                               passed=row["passed"], reason=row.get("reason", ""),
                               afterSwitchUSD=sum(t["charge"]["amount"] for t in turns[i:]),
                               taskUSD=row["metrics"]["cost"]))
    joint = {arm: [r for r in new[arm] if r["id"] in focus] + extra[arm] for arm in extra}
    for arm, rows in joint.items():
        summary.append(dict(batch="combined18", arm=arm, **stats(rows, 12)))
        print(arm, summary[-1])
    high = {k: [c for c in rows if c["risk"] == "high"] for k, rows in joint.items()}
    for arm, rows in high.items():
        print(arm, "pre-labelled high risk (15 x 12)", stats(rows, 12))
    # A descriptive subset only. The primary comparison keeps *all* 18 tasks and both arms.
    for arm, rows in joint.items():
        for issue in ("TOOL_ARGUMENTS", "EDIT_FORMAT"):
            eligible = [row for row in rows if issue in routes["new"][row["id"]]["upgrades"]]
            print(arm, "planned", issue, stats(eligible, 12))
        by_error = defaultdict(list)
        for row in rows:
            issue = row["metrics"]["traces"][0].get("issue")
            if issue in routes["new"][row["id"]]["upgrades"]:
                by_error[issue].append(row)
        for issue, subset in by_error.items():
            print(arm, "eligible first-turn", issue, sum(r["passed"] for r in subset), "/", len(subset),
                  "actual switches", len(switches(subset)))
    for key, t in bank.items():
        row = dict(id=key, group=t["group"], language=t["language"], risk=t["risk"])
        for version, arms in (("old", old), ("new", new), ("combined18", joint)):
            if version == "combined18" and key not in focus:
                continue
            if version != "combined18":
                pick = routes[version][key]
                row.update({version+"Kind":pick["kind"], version+"Risk":pick["risk"],
                            version+"Model":pick["first"]["model"], version+"Effort":pick["first"]["effort"]})
            for arm, rows in arms.items():
                sample = [c for c in rows if c["id"] == key]
                row[version+arm+"Passed"] = sum(c["passed"] for c in sample)
                row[version+arm+"USD"] = sum(c["metrics"]["cost"] for c in sample)
                if arm == "adaptive":
                    row[version+"Switches"] = len(switches(sample))
        detail.append(row)
    for side in routes:
        print(side, "classification", sum(r[side+"Kind"] == r["group"] for r in detail),
              "refactors", sum(r[side+"Kind"] == r["group"] == "refactor" for r in detail))
    for label, reference, candidate, n in (
            ("new vs old (keep)", old["risk"], new["risk"], 3),
            ("new vs old (upgrade)", old["adaptive"], new["adaptive"], 3),
            ("new vs Kimi", new["Kimi"], new["adaptive"], 3),
            ("upgrade vs keep (full)", new["risk"], new["adaptive"], 3),
            ("upgrade vs keep (18 x 12)", joint["risk"], joint["adaptive"], 12),
            ("upgrade vs keep (15 x 12, exploratory)", high["risk"], high["adaptive"], 12)):
        print(label)
        interval(reference, candidate, n)
    print("Switch successes and failures", Counter((x["batch"], x["issue"], x["passed"]) for x in events))
    if "--csv" in sys.argv:
        write("summary.csv", summary)
        write("cases.csv", sorted(detail, key=lambda row: row["id"] not in focus))
        if events:
            write("switches.csv", events)


if __name__ == "__main__":
    main()
