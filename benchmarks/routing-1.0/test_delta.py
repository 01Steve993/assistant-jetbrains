from decimal import Decimal
import unittest

import delta


class DeltaTests(unittest.TestCase):
    def setUp(self):
        self.before = dict(first=dict(model="a", effort="LOW", window=2048), kind="qa",
                           risk="LOW", upgrades={}, reason="old explanation")
        self.trace = dict(model="a", effort="LOW", charge=dict(amount=Decimal(".01"), currency="USD",
                                                               source="reported"))
        self.metrics = dict(routed=True, kind="qa", risk="LOW", rounds=1, effort="LOW",
                            cost=Decimal(".01"), traces=[self.trace])

    def test_reuse_requires_same_action(self):
        self.assertTrue(delta.identical(self.before, dict(self.before, reason="new explanation")))
        for new in [dict(kind="retrieval"), dict(risk="HIGH"), dict(upgrades={"TOOL_BATCH": self.before["first"]})]:
            self.assertFalse(delta.identical(self.before, self.before | new))
        for new in [dict(model="b"), dict(effort="HIGH"), dict(window=4096)]:
            self.assertFalse(delta.identical(self.before, dict(self.before, first=self.before["first"] | new)))

    def test_observed_decision_and_reported_cost(self):
        def check(m):
            return delta.receipt(m, self.before, ["a", "b"])
        self.assertEqual(check(self.metrics), Decimal(".01"))
        for patch in (dict(cost=0), dict(rounds=2), dict(risk="HIGH"), dict(routed=False), dict(traces=[])):
            with self.assertRaises(ValueError):
                check(self.metrics | patch)
        for patch in (dict(model="b"), dict(effort="MAX"), dict(charge=None),
                      dict(charge=self.trace["charge"] | {"source": "estimated"})):
            with self.assertRaises(ValueError):
                check(self.metrics | dict(traces=[self.trace | patch]))

    def test_no_unplanned_or_immediate_upgrade(self):
        decision = dict(self.before, risk="HIGH", upgrades={"TOOL_BATCH": dict(model="b", effort="HIGH")})
        retry = self.trace | dict(issue="TOOL_BATCH")
        up = self.trace | dict(model="b", effort="HIGH", upgrade="TOOL_BATCH", offsetMs=15)
        m = dict(self.metrics, traces=[retry, retry, up], rounds=3, cost=Decimal(".03"), risk="HIGH")
        self.assertEqual(delta.receipt(m, decision, ["a", "b"]), Decimal(".03"))
        with self.assertRaises(ValueError):
            delta.receipt(m, dict(decision, upgrades={}), ["a", "b"])
        with self.assertRaises(ValueError):
            delta.receipt(dict(m, traces=[retry, up], rounds=2, cost=Decimal(".02")), decision, ["a", "b"])

    def test_no_reordering_or_dropping_cases(self):
        self.assertEqual(delta.select(["a", "b", "c"], ["b"]), ["a", "c"])
        for wrong in (["a", "a"], ["z"]):
            with self.assertRaises(ValueError):
                delta.select(["a", "b", "c"], wrong)


if __name__ == "__main__":
    unittest.main()
