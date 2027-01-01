from copy import deepcopy
from decimal import Decimal
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from paired_report import compare_prefix, check_timing


def record(models, reused):
    traces = [dict(model=m, effort="LOW", outputLimit=800, tools=[],
                   charge=dict(currency="USD", source="reported", amount=Decimal("0.01")))
              for m in models]
    traces[0]["issue"] = "EDIT_FORMAT"
    return dict(id="case", trial=1, metrics=dict(traces=traces, rounds=len(traces), risk="HIGH",
                cost=Decimal("0.01") * len(traces)), proof=dict(first=1, reused=reused,
                digests=[c * 64 for c in models]))


class SharedFailure(unittest.TestCase):
    def test_model_turns_failures_and_charges_must_match(self):
        base, fork = record("aa", 0), record("ab", 1)
        compare_prefix(base, fork, 1)
        for key, value in (("model", "b"), ("effort", "HIGH"), ("outputLimit", 900),
                           ("charge", {}), ("issue", "EDIT_ANCHOR")):
            wrong = deepcopy(fork)
            wrong["metrics"]["traces"][0][key] = value
            with self.assertRaises(ValueError):
                compare_prefix(base, wrong, 1)
        fork["proof"]["digests"][0] = "e" * 64
        with self.assertRaises(ValueError):
            compare_prefix(base, fork, 1)

    def test_timing(self):
        r = record("aab", 0)
        traces = r["metrics"]["traces"]
        traces[1]["issue"] = traces[2]["upgrade"] = "EDIT_FORMAT"
        self.assertEqual(check_timing("delayed", r), 2)
        for policy in ("keep", "immediate"):
            with self.assertRaises(ValueError):
                check_timing(policy, r)
        traces[0]["issue"] = "EDIT_ANCHOR"
        with self.assertRaises(ValueError):
            check_timing("delayed", r)
        r = record("ab", 1)
        r["metrics"]["traces"][1]["upgrade"] = "EDIT_FORMAT"
        self.assertEqual(check_timing("immediate", r), 1)
        with self.assertRaises(ValueError):
            check_timing("delayed", r)
