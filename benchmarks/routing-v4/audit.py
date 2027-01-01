"""Recompute the paired CodeTwill comparison without making model requests."""
import gzip
import json
import sys
from collections import defaultdict
from decimal import Decimal
from hashlib import sha256
from pathlib import Path
from random import Random

folder = Path(__file__).resolve().parent
sys.path.insert(0, str(folder.parents[1] / "scripts"))
import routing_report as rr

calibration = gzip.decompress((folder.parent / "routing-v3/calibration.json.gz").read_bytes())
lock = json.loads(calibration, parse_float=Decimal)["freeze"]
versions = {
    "old": "9a2a44dddd8212c50ee98fadf1b529ee83753c6ab5e9fcad2adf7d41c6ae59e8",
    "new": "f8ebac24e3af52b23c8fa7290ae13301d172ca5f2fc1afc21ee3d97c1fa6d01d",
}
controls = {lock["best"]: "Kimi", "deepseek/deepseek-v4.1-flash-1214": "DeepSeek"}


def load(version):
    raw = gzip.decompress((folder / f"{version}.json.gz").read_bytes())
    report = json.loads(raw, parse_float=Decimal)
    assert report["pluginSha256"] == versions[version] and report["mode"] == "live"
    assert report["split"] == "fresh" and report["repeat"] == 3 and report["currency"] == "USD"
    assert report["evidenceVersion"] == sha256(calibration).hexdigest()
    assert report["matrix"] == {k: [v] if k in controls else [] for k, v in lock["selected"].items()}
    assert all(report[k] == lock[k] for k in ("backend", "base", "catalog", "ide", "maxRounds"))
    assert rr.matches_split(report) and not rr.interruption(report)
    rr.render(report)  # Check trials, costs, actual model and effort, and upgrade safety.
    charges = []
    arms = {}
    for run in report["runs"]:
        if run["strategy"] == "fixed":
            name = controls[run["model"]]
            assert run["effort"] == lock["selected"][run["model"]]
        else:
            assert run["strategy"] == "adaptive"
            name = "Auto"
        assert name not in arms
        arms[name] = run["cases"]
        for case in run["cases"]:
            for t in case["metrics"]["traces"]:
                charge = t["charge"]
                assert charge["currency"] == "USD" and charge["source"] == "reported"
                charges.append(charge["amount"])
    assert set(arms) == {"Kimi", "DeepSeek", "Auto"}
    assert sum(charges) == report["knownSpend"] <= report["budget"] <= Decimal("4.18")
    print(version, len(charges), "requests, USD", sum(charges))
    return report, arms


def totals(cases):
    grouped = defaultdict(list)
    for c in cases:
        grouped[c["id"]].append(c)
    return {k: (sum(c["passed"] for c in rows), float(sum(c["metrics"]["cost"] for c in rows)))
            for k, rows in grouped.items()}


def interval(reference, candidate, ids):
    """Paired bootstrap: preserve all attempts and costs for every sampled task."""
    left, right = totals(reference), totals(candidate)
    pairs = [(*left[k], *right[k]) for k in ids]
    rng = Random(53)
    rates, stable, ratios = [], [], []
    for _ in range(10000):
        draw = rng.choices(pairs, k=len(pairs))
        a, ca, b, cb = map(sum, zip(*draw))
        rates.append(100 * (b - a) / (len(ids) * 3))
        stable.append(sum((y == 3) - (x == 3) for x, _, y, _ in draw))
        ratios.append(100 * cb * a / (ca * b))
    for label, values in (("pass delta (pp)", rates), ("stable delta", stable), ("cost per pass ratio (%)", ratios)):
        values.sort()
        print(f"{label} 95% interval [{values[249]:.2f}, {values[9749]:.2f}]")


if __name__ == "__main__":
    if not __debug__:
        sys.exit("Verification requires Python assertions.")
    old, before = load("old")
    new, after = load("new")
    assert all(old[k] == new[k] for k in ("protocol", "suiteVersion", "matrix", "planned", "pricingVersion"))
    print("Total USD", old["knownSpend"] + new["knownSpend"])
    for name, arms in (("old", before), ("new", after)):
        for model, cases in arms.items():
            stats = rr.aggregate(cases, 3)
            print(name, model, "passes", stats["successes"], "majority", len(stats["majority"]),
                  "stable", len(stats["stable"]), "high", stats["highSuccesses"],
                  "USD", stats["total"], f'USD/pass {stats["unit"]:.9f}', "P95 ms", stats["p95"])
        decisions = {}
        for c in arms["Auto"]:
            m = c["metrics"]
            first = m["traces"][0]
            decision = (m["kind"], m["risk"], first["model"], first["effort"])
            assert decisions.setdefault(c["id"], decision) == decision
        labels = {c["id"]: c["group"] for c in arms["Auto"]}
        correct = [k for k, kind in labels.items() if decisions[k][0] == kind]
        print("Classified", len(correct), "refactors", sum(labels[k] == "refactor" for k in correct))
        for model, cases in arms.items():
            rest = [c for c in cases if (c["language"], c["group"]) != ("kotlin", "retrieval")]
            assert len(rest) == 204
            print(name, model, "excluding Kotlin retrieval", sum(c["passed"] for c in rest), "/ 204")
    auto = rr.aggregate(after["Auto"], 3)
    kimi = rr.aggregate(after["Kimi"], 3)
    print("Within 5 pp:", 100 * (kimi["successes"] - auto["successes"]) <= 5 * len(after["Auto"]))
    print("At most 25% of Kimi cost/pass:", auto["unit"] * 4 <= kimi["unit"])
    print("New Auto vs previous Auto")
    interval(before["Auto"], after["Auto"], new["planned"])
    print("New Auto vs new Kimi")
    interval(after["Kimi"], after["Auto"], new["planned"])
