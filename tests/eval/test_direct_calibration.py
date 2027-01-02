"""Development-only direct routing profiles. Never contact a service or read a raw run."""
from copy import deepcopy
import gzip
import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import direct_calibration as direct


class DirectCalibration(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.data = gzip.decompress(direct.SOURCE.read_bytes())
        cls.reports = json.loads(cls.data)

    def test_pinned_source_and_bundle(self):
        with self.assertRaises(ValueError):
            direct.resource(self.data + b" ")
        actual = direct.resource(self.data)
        self.assertEqual(actual, direct.BUNDLE.read_bytes())
        rows = json.loads(actual)["profiles"]
        self.assertEqual(24, len(rows))
        self.assertEqual(1197, sum(len(r["usages"]) for r in rows))
        self.assertEqual(751, sum(r["successes"] for r in rows))
        self.assertTrue(all(r["count"] == 12 and r["trials"] == 3 for r in rows))
        for forbidden in ("prompt", "content", "response", "answer", "path", "reasoning_content",
                          "startedAtMs", "attachments", "sources", "tool_call_id"):
            self.assertNotIn(f'"{forbidden}":', self.data.decode())

    def test_mixed_or_unverified_matrix(self):
        for key, value in (("mode", "offline"), ("split", "release"), ("base", "https://invalid.example"),
                           ("protocol", "another"), ("suiteVersion", "older"), ("pluginSha256", "new"),
                           ("repeat", 1), ("stopReason", "cost_unknown"), ("evidenceVersion", "tuned")):
            with self.subTest(key=key), self.assertRaises(ValueError):
                reports = deepcopy(self.reports)
                reports["deepseek"][key] = value
                direct.profiles(reports)

    def test_incomplete_or_mixed_results(self):
        for section, key, value in (
            ("run", "strategy", "adaptive"), ("run", "effort", "high"), ("run", "model", "unknown"),
            ("case", "language", "unknown"), ("case", "group", "unverified"), ("case", "trial", 7),
            ("case", "id", "another"), ("case", "passed", 1), ("metrics", "routed", True),
            ("metrics", "cost", None), ("trace", "model", "unknown"), ("trace", "effort", "HIGH"),
            ("trace", "finished", False), ("trace", "charge", None), ("trace", "usage", None),
            ("usage", "cachedInput", -1), ("usage", "output", 0), ("usage", "cacheWrite", 1)
        ):
            with self.subTest(section=section, key=key), self.assertRaises(ValueError):
                reports = deepcopy(self.reports)
                run = reports["openai"]["runs"][0]
                case = run["cases"][0]
                metrics = case["metrics"]
                trace = metrics["traces"][0]
                dict(run=run, case=case, metrics=metrics, trace=trace, usage=trace["usage"])[section][key] = value
                direct.profiles(reports)
        for mutation in ("duplicate", "missing"):
            reports = deepcopy(self.reports)
            rows = reports["deepseek"]["runs"][1]["cases"]
            if mutation == "duplicate":
                rows[0] = rows[-1]
            else:
                rows.pop()
            with self.assertRaises(ValueError):
                direct.profiles(reports)
