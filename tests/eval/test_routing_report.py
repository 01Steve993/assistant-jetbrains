"""Reject comparisons that could turn an incomplete, leaked or simulated run into a claim."""
import sys
import unittest
from decimal import Decimal
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import routing_report as rr


def sample(i, trial, ok, risk="high", cost="0.1"):
    metrics = dict(rounds=1, cost=Decimal(cost), durationMs=500, firstTokenMs=10, firstVisibleMs=100,
                   traces=[dict(model="test", effort="DEFAULT", tools=[], usage=dict(input=32, output=16))])
    return dict(id=str(i), group="fix", trial=trial, passed=ok, risk=risk, family=str(i), metrics=metrics)


class RoutingReport(unittest.TestCase):
    def setUp(self):
        self.records = [sample(i, t, t <= i) for i in range(4) for t in (1, 2, 3)]

    def test_attempts_and_questions_are_different_units(self):
        s = rr.aggregate(self.records, 3)
        self.assertEqual(s["majority"], {"2", "3"})
        self.assertEqual(s["stable"], {"3"})
        self.assertEqual(s["successes"], 6)
        self.assertEqual(s["unit"], Decimal("0.2"))
        self.assertIsNone(rr.aggregate(self.records[:2], 3)["unit"])
        del self.records[1]["metrics"]["cost"]
        self.assertIsNone(rr.aggregate(self.records, 3)["unit"])

    def test_interrupted_or_unrepeatable(self):
        for report in [dict(mode="offline"), dict(mode="live", split="pilot"),
                       dict(mode="live", split="holdout"), dict(mode="live", split="dev", stopReason="interrupted")]:
            with self.assertRaises(ValueError):
                rr.evidence(report)

    def test_gates(self):
        s = rr.aggregate(self.records, 3)
        faster = dict(s, unit=Decimal("0.18"))
        self.assertTrue(rr.accept(s, faster))
        for changed in [dict(p95=601), dict(highStable=set()), dict(unit=None), dict(unit=Decimal("0.181")),
                        dict(majority={"1"}), dict(highMajority=set()), dict(stable=set())]:
            self.assertFalse(rr.accept(s, dict(faster, **changed)))

    def test_no_stability_from_one_observation(self):
        s = rr.aggregate([sample(1, 1, True)], 1)
        self.assertIsNone(s["stable"])
        self.assertFalse(rr.accept(s, s))

    def test_upgrade_must_be_once_and_same_pool(self):
        run = dict(model="auto-adaptive", strategy="adaptive")
        m = self.records[0]["metrics"]
        rr.validate_route(run, m, {"test"})
        with self.assertRaises(ValueError):
            rr.validate_route(run, m, {"other"})
        m["traces"].append(dict(model="other", effort="DEFAULT", upgrade="EDIT_ANCHOR"))
        with self.assertRaises(ValueError):
            rr.validate_route(run, m, {"test", "other"})

    def test_complete_dev_contract(self):
        import routing_suite
        dev = [c for c in routing_suite.cases.values() if c["split"] == "dev"]
        runs = []
        for name in ("model-a", "model-b"):
            cases = []
            for t in dev:
                c = sample(t["id"], 1, True)
                c.update(group=t["group"], family=t["family"], language=t["language"], risk=t["risk"])
                m = c["metrics"]
                m["outcome"] = "proposed" if t["mode"] == "edit" else "completed"
                m["traces"][0].update(model=name, charge=dict(currency="USD", amount=m["cost"], source="reported"))
                cases.append(c)
            runs.append(dict(model=name, strategy="fixed", effort="default", cases=cases))
        data = dict(runs=runs, mode="live", split="dev", planned=[t["id"] for t in dev], repeat=1, maxRounds=6,
                    backend="openrouter", base="https://openrouter.ai/api/v1", evidenceVersion="bundled",
                    suiteVersion="suite", protocol="suite-code", pluginSha256="plugin", pricingVersion="price",
                    currency="USD", catalog=[dict(id=r["model"]) for r in runs])
        self.assertIn("未满足", rr.render(data))
        profiles = rr.evidence(data)["profiles"]
        self.assertEqual(len(profiles), 12)
        self.assertTrue(all(p["passed"] == 12 and len(p["usages"]) == 12 for p in profiles))
        self.assertTrue(all(not (p.keys() & {"prompt", "answer", "trial", "id"}) for p in profiles))
        with self.assertRaises(ValueError):
            rr.evidence(dict(data, planned=data["planned"][:-1]))
        runs[0]["cases"][0]["metrics"]["cost"] = Decimal("1")
        with self.assertRaises(ValueError):
            rr.render(data)
        del runs[0]["cases"][0]["metrics"]["cost"]
        with self.assertRaises(ValueError):
            rr.evidence(data)
