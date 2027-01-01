"""Release protocol regressions. These never send a network request."""
from decimal import Decimal
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import release_eval as campaign
import release_report as report


class Protocol(unittest.TestCase):
    def test_full_counterbalanced_schedule_and_single_spending_window(self):
        blocks = campaign.schedule()
        self.assertEqual(len(blocks), 12)
        self.assertEqual(sum(b["tasks"] * 2 for b in blocks), 1120)
        self.assertEqual([b["build"] for b in blocks[::2]], ["old", "new"] * 3)
        self.assertEqual([b["trial"] for b in blocks if b["split"]], [1, 1, 2, 2, 3, 3])
        self.assertEqual(campaign.remaining(Decimal("0.5"), Decimal("0.210000000005")), Decimal("0.28999999"))
        with self.assertRaises(ValueError):
            campaign.remaining(Decimal("0.5"), Decimal("0.499999999"))
        self.assertEqual(len(campaign.inventory()["release"]), 72)

    def test_success_cost_includes_failed_attempts_but_no_success_is_not_free(self):
        a = report.score([[True, True, False], [False, False, False]], [1, 1, 3, 1, 1, 1])
        self.assertEqual((a["majority"], a["stable"], a["variable"], a["never"]), (1, 0, 1, 1))
        self.assertEqual(a["costPerSuccess"], 4)
        self.assertIsNone(report.score([[False] * 3], [0, 0, 0])["costPerSuccess"])
        self.assertIsNone(report.score([[True] * 3], [1, 1, None])["costPerSuccess"])
        with self.assertRaises(ValueError):
            report.score([[True, False]], [1, 1])
        with self.assertRaises(ValueError):
            report.score([[True] * 3], [1, 1])

    def test_gate_checks_high_risk_p95_and_per_success_cost(self):
        a = dict(overall=dict(majority=62, stable=60, costPerSuccess=1.0),
                 high=dict(majority=27, stable=24), latency=dict(total=100))
        self.assertFalse(report.gate(a, a, auto=True)["preservesAndSaves"])
        candidate = dict(a, overall=dict(a["overall"], costPerSuccess=0.9), latency=dict(total=120))
        self.assertTrue(report.gate(a, candidate, auto=True)["preservesAndSaves"])
        self.assertFalse(report.gate(a, dict(candidate, high=dict(majority=26, stable=25)), auto=True)["quality"])
        self.assertFalse(report.gate(a, dict(candidate, latency=dict(total=121)))["latency"])
        self.assertFalse(report.gate(a, dict(candidate, overall=dict(candidate["overall"], costPerSuccess=None)),
                                     auto=True)["preservesAndSaves"])

    def test_paired_bootstrap_never_reassigns_repeats_to_other_tasks(self):
        both = [(1, 1, "src"), (0, 0, "src"), (1, 1, "other")]
        self.assertEqual(report.interval(both), [0.0, 0.0])
        self.assertEqual(report.interval([(0, 1, "src"), (1, 0, "src"), (0, 0, "other")]), [0.0, 0.0])
        self.assertEqual(report.interval([(0, 1, "src"), (0, 1, "other")]), [1.0, 1.0])
