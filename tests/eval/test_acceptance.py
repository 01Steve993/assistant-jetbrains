"""One final comparison, with release questions registered separately from all tuning splits."""
from collections import Counter
from itertools import product
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import routing_suite as bank

tasks = [t for t in bank.cases.values() if t["split"] == "release"]


class Acceptance(unittest.TestCase):
    def test_new_cases_have_balanced_risk_and_independent_sources(self):
        cells = product(("python", "kotlin", "java"),
                        ("qa", "retrieval", "fix", "refactor", "style", "recovery"),
                        ("ordinary", "high"))
        self.assertEqual(Counter((t["language"], t["group"], t["risk"]) for t in tasks), dict.fromkeys(cells, 2))
        self.assertEqual(len({t["rootCause"] for t in tasks}), 72)
        historical = [t for t in bank.cases.values() if t["split"] != "release"]
        self.assertEqual(len(historical), 432)
        for field in ("family", "repo", "symbol", "prompt"):
            self.assertFalse({t[field] for t in historical} & {t[field] for t in tasks}, field)
        origins = [t["origin"] for t in tasks if t["group"] in ("fix", "recovery")]
        self.assertEqual(len(set(origins)), 24)
        for url in origins:
            self.assertRegex(url, r"^https://github.com/[\w.-]+/[\w.-]+/pull/\d+$")

    def test_all_six_workflows_have_a_measurable_outcome(self):
        self.assertTrue(tasks)
        for t in tasks:
            key = t["id"]
            oracle = bank.oracles[key]
            self.assertTrue(t["rootCause"] and t["origin"])
            self.assertNotIn("https://github.com/", t["prompt"])
            if t["mode"] == "ask":
                self.assertTrue(t["citations"] and oracle["answer"] != oracle["fault"], key)
            else:
                self.assertIn("eq(", oracle["tests"], key)
                self.assertNotEqual(t["edits"], oracle["bad"], key)
                self.assertGreaterEqual(oracle["tests"].count("eq("), 3, key)
            if t["group"] == "refactor":
                self.assertGreaterEqual(len({e["path"] for e in t["edits"]}), 2, key)
            if t["group"] == "recovery":
                self.assertTrue(t["history"] and t["visibleTest"] in t["sources"], key)
            if t["group"] == "style":
                self.assertTrue(len(t["sources"]) > 1 and oracle["rules"], key)
            if t["group"] == "retrieval":
                self.assertGreaterEqual(len(t["sources"]), 3, key)
                self.assertGreaterEqual(len(t["citations"]), 3, key)
                self.assertNotIn("current", t, key)
                self.assertNotIn("attachments", t, key)


    def test_client_must_delegate_even_when_a_constant_passes_some_probes(self):
        import routing_checks as checks
        t = bank.cases["py-decoded-pairs"]
        files = checks._apply(t["edits"])
        files[t["clientPaths"][0]] = "def caption_body(text):\n    return text.partition(':')[2]  # split_caption(text)"
        self.assertIn("delegate", checks._conventions(t, files))
        files[t["clientPaths"][0]] = "from x import split_caption as read\ndef caption_body(text):\n    return read(text)[1]"
        self.assertFalse(checks._conventions(t, files))

    def test_migrated_options_must_be_keyword_only(self):
        import routing_checks as checks
        t = bank.cases["py-named-increment"]
        files = checks._apply(t["edits"])
        key = t["edits"][0]["path"]
        self.assertIsNone(checks.grade(t["id"], files, "")[0])
        files[key] = files[key].replace("base, *, discount", "base, discount")
        self.assertEqual(checks.grade(t["id"], files, "")[0], "test_failure")

    def test_public_recovery_checks_reproduce_the_reported_failure(self):
        import routing_checks as checks
        for language in ("python", "java", "kotlin"):
            group = [t for t in tasks if t["language"] == language and t["group"] == "recovery"]
            self.assertEqual(len(group), 4)
            batch = [(t["id"], checks._project(t, {})) for t in group]
            from unittest.mock import patch
            visible = {k: dict(tests=bank.oracles[k]["tests"].splitlines()[-1]) for k, _ in batch}
            with patch.dict(bank.oracles, visible):
                self.assertEqual(checks._behavior(language, batch), (None, {k for k, _ in batch}))
