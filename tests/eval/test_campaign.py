"""Release protocol regressions. These never send a network request."""
from decimal import Decimal
import json
import runpy
from tempfile import TemporaryDirectory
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

    def test_default_forecast_and_pressure_use_distinct_reasoning_settings(self):
        sample_bank = runpy.run_path("benchmarks/release-1.0/estimate.py")["sample_bank"]
        primary, stress = sample_bank()
        fixed = [t for (suite, arm, _), tasks in primary.items() if (suite, arm) == ("release", "fixed") for t in tasks]
        self.assertEqual(len(fixed), 72)
        self.assertEqual({s["effort"] for t in fixed for s in t}, {"DEFAULT"})
        extra = [t for (arm, _), tasks in stress.items() if arm == "fixed" for t in tasks]
        self.assertEqual({s["effort"] for t in extra for s in t}, {"MAX"})

    def test_unrecorded_request_kinds_and_repairs_are_not_measured_zeroes(self):
        trace = dict(model="first", effort="DEFAULT", durationMs=20)
        item = dict(toolCalls=1, duplicates=0, durationMs=41, traces=[trace, trace.copy()])
        data = report.measurements([dict(passed=True, metrics=item)])
        self.assertEqual(data["kinds"]["unknown"], 2)
        self.assertIsNone(data["repairs"])
        item["traces"][0] = dict(trace, kind="INITIAL")
        item["traces"][1] = dict(trace, kind="CONTEXT")
        data = report.measurements([dict(passed=True, metrics=item)])
        self.assertEqual(data["repairs"], 0)
        self.assertEqual(data["kinds"]["CONTEXT"], 1)

    def test_release_cannot_credit_edits_without_scoring_evidence(self):
        case = dict(id="a", group="refactor", passed=True, metrics=dict(outcome="proposed", rounds=1,
                    toolCalls=0, durationMs=10, traces=[dict(tools=[])]))
        payload = dict(suite="routing", split="release", suiteVersion="v", mode="offline", backend="scripted",
                       maxRounds=6, pluginSha256="1" * 64, model="fixed", effort="low", cases=[case])
        with TemporaryDirectory() as folder:
            path = Path(folder) / "test.json"
            path.write_text(json.dumps(payload))
            with self.assertRaises(ValueError):
                report.compare["read_report"](path)
            case["checks"] = dict(behavior=True, missed=[])
            path.write_text(json.dumps(payload))
            report.compare["read_report"](path)

    def test_paired_bootstrap_never_reassigns_repeats_to_other_tasks(self):
        both = [(1, 1, "src"), (0, 0, "src"), (1, 1, "other")]
        self.assertEqual(report.interval(both), [0.0, 0.0])
        self.assertEqual(report.interval([(0, 1, "src"), (1, 0, "src"), (0, 0, "other")]), [0.0, 0.0])
        self.assertEqual(report.interval([(0, 1, "src"), (0, 1, "other")]), [1.0, 1.0])
