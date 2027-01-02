from copy import deepcopy
from decimal import Decimal
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from paired_report import compare_prefix, check_timing, reconstruct


def record(models, reused):
    traces = [dict(model=m, effort="LOW", outputLimit=800, tools=[], offsetMs=10,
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
        self.assertEqual(check_timing("delayed", r), 2)
        traces[0]["issue"] = "PROPOSAL_REJECTED"
        with self.assertRaises(ValueError):
            check_timing("delayed", r)
        gap = record("aaab", 0)
        gap["metrics"]["traces"][2]["issue"] = gap["metrics"]["traces"][3]["upgrade"] = "TOOL_ARGUMENTS"
        with self.assertRaises(ValueError):
            check_timing("delayed", gap)
        gap["metrics"]["traces"][0]["issue"] = "TOOL_ARGUMENTS"
        self.assertEqual(check_timing("delayed", gap), 3)
        r = record("ab", 1)
        r["metrics"]["traces"][1]["upgrade"] = "EDIT_FORMAT"
        self.assertEqual(check_timing("immediate", r), 1)
        with self.assertRaises(ValueError):
            check_timing("delayed", r)

    def test_forked_attempts_count_the_prefix_once(self):
        runs = [dict(strategy=k, cases=[]) for k in ("delayed", "immediate", "keep")]
        batch = dict(repeat=6, planned=list(map(str, range(72))), runs=runs, mode="live", currency="USD",
                     maxRounds=6, backend="openrouter", catalog=[dict(id="a"), dict(id="b")],
                     knownSpend=Decimal("4.40"), budget=Decimal("6.30"))

        def add(group, key, trial, models, reused=0, failed=False):
            row = record(models, reused)
            row.update(id=key, trial=trial, passed=True)
            row["metrics"].update(outcome="proposed")
            traces = row["metrics"]["traces"]
            if not failed:
                del traces[0]["issue"], row["proof"]["first"]
            if group == 1:
                traces[1]["upgrade"] = "EDIT_FORMAT"
            if len(models) == 3:
                traces[1]["issue"] = "EDIT_FORMAT"
                if group == 0:
                    traces[2]["upgrade"] = "EDIT_FORMAT"
            runs[group]["cases"].append(row)

        for item in batch["planned"]:
            for trial in range(1, 7):
                if (item, trial) != ("0", 1):
                    add(0, item, trial, "a")
        for t in (1, 7, 13):
            add(0, "0", t, "aab" if t == 1 else "aa", int(t > 1), True)
            add(1, "0", t, "ab", 1, True)
        add(2, "0", 1, "aaa", 2, True)
        main, attempts, paid = reconstruct(batch)
        self.assertEqual((len(main), len(attempts), paid), (432, 1, 440))
        self.assertIs(attempts[0][1]["keep"], attempts[0][1]["delayed"])
        self.assertIsNot(attempts[0][0]["keep"], attempts[0][0]["delayed"])
        with self.assertRaises(ValueError):
            reconstruct(dict(batch, knownSpend=Decimal("4.41")))
        runs[2]["cases"].clear()
        with self.assertRaises((KeyError, ValueError)):
            reconstruct(dict(batch, knownSpend=Decimal("4.39")))
