"""Verify this paired experiment and resample whole tasks. Offline, no API credentials."""
import gzip
import json
import sys
from decimal import Decimal
from hashlib import sha256
from pathlib import Path
from random import Random

folder = Path(__file__).resolve().parent
sys.path.insert(0, str(folder.parents[1] / "scripts"))
import routing_report as rr


def target(row):
    return row["model"], row["effort"].upper()


def verify(report):
    previous = (folder / "before.json").read_bytes()
    frozen = gzip.decompress((folder / "calibration.json.gz").read_bytes())
    baseline = json.loads(previous)
    assert sha256(previous).hexdigest() == rr.BEFORE_SHA == report["baselineVersion"]
    assert sha256(frozen).hexdigest() == baseline["evidence"] == report["evidenceVersion"]
    lock = json.loads(frozen, parse_float=Decimal)["freeze"]
    assert all(report[k] == lock[k] for k in ("backend", "base", "catalog", "ide", "maxRounds"))
    assert report["matrix"] == {k: [v] for k, v in lock["selected"].items()}
    assert report["mode"] == "live" and report["split"] == "blind" and report["repeat"] == 3
    assert rr.matches_split(report) and not rr.interruption(report)
    rr.render(report)  # Validates pairings, charges, upgrade boundaries and model choices.
    assert len(report["runs"]) == 8
    charges = []
    groups = {}
    for run in report["runs"]:
        strategy = run["strategy"]
        for c in run["cases"]:
            m = c["metrics"]
            for step in m["traces"]:
                charge = step["charge"]
                assert charge["source"] == "reported" and charge["currency"] == "USD"
                charges.append(charge["amount"])
            if strategy in ("before", "before_risk"):
                expected = baseline["decisions"][c["id"]]
                assert all(expected[k] == m[k] for k in ("kind", "risk"))
                active = expected["first"]
                for step in m["traces"]:
                    if step.get("upgrade"):
                        active = expected["upgrades"][step["upgrade"]]
                    assert target(step) == target(active)
        if strategy != "fixed":
            groups[strategy] = run["cases"]
    assert set(groups) == {"legacy", "before", "before_risk", "risk", "adaptive"}
    assert sum(charges) == report["knownSpend"] <= report["budget"]
    print(f"{len(charges)} requests, USD {sum(charges)}")
    return groups["before"], groups["adaptive"]


def resample(previous, current, ids):
    def outcomes(rows, key):
        cases = [c for c in rows if c["id"] == key]
        return sum(c["passed"] for c in cases), float(sum(c["metrics"]["cost"] for c in cases))

    pairs = [(*outcomes(previous, key), *outcomes(current, key)) for key in ids]
    rng = Random(53)
    deltas = {"pass rate (pp)": [], "stable tasks": [], "cost per pass (%)": []}
    for _ in range(10000):
        draw = rng.choices(pairs, k=len(pairs))
        a, ca, b, cb = map(sum, zip(*draw))
        deltas["pass rate (pp)"].append(100 * (b - a) / (len(ids) * 3))
        deltas["stable tasks"].append(sum((y == 3) - (x == 3) for x, _, y, _ in draw))
        deltas["cost per pass (%)"].append(100 * (cb * a / (ca * b) - 1))
    for metric, values in deltas.items():
        values.sort()
        print(f"{metric}, 95% interval [{values[249]:.2f}, {values[9749]:.2f}]")


if __name__ == "__main__":
    if not __debug__:
        sys.exit("Verification requires Python assertions.")
    data = json.loads(gzip.decompress((folder / "blind.json.gz").read_bytes()), parse_float=Decimal)
    before, after = verify(data)
    print("Numerical gate vs previous:", rr.accept(rr.aggregate(before, 3), rr.aggregate(after, 3), savings_only=True))
    resample(before, after, data["planned"])
