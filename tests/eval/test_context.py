"""Control cases for same-package edits and multi-file retrieval."""
import os
from pathlib import Path
import sys
from tempfile import NamedTemporaryFile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import context_suite as suite
import context_checks
import eval as runner


class ContextChecks(unittest.TestCase):
    def test_tasks_are_independent(self):
        self.assertEqual(len(suite.cases), 16)
        self.assertEqual(len(suite.examples), 8)
        self.assertEqual(len(set(suite.examples.values())), 8)
        for key, case in suite.cases.items():
            self.assertEqual(set(case["sources"]) - suite.sources.keys(), set())
            if case["edits"]:
                edit, = case["edits"]
                path = edit["path"]
                self.assertEqual(Path(suite.examples[key]).parent, Path(path).parent)
                self.assertNotIn(suite.examples[key], case["prompt"])
                self.assertEqual(suite.sources[path].count(edit["before"]), 1)
                self.assertNotIn(edit["after"], suite.sources[path])
                continue
            self.assertEqual(len(set(case["citations"])), len(case["citations"]))
            for location in case["citations"]:
                file, row = location.split(":")
                code = suite.sources[file].splitlines()[int(row) - 1]
                self.assertFalse(code.strip().startswith(("from ", "import ", "#", "//")))
                self.assertTrue(any(word in code for word in [case["symbol"], *case.get("aliases", [])]))

    def test_retrieval_replay_never_invents_a_location(self):
        for case in suite.cases.values():
            if case["group"] == "retrieval":
                prompt = "用户要求\n" + case["prompt"] + "\n\nTool find_symbol (key)\n[import] foo.py:3 import x\n"
                self.assertNotIn("`", runner.scripted(prompt, False, suite))
                self.assertEqual(runner.scripted(prompt + "foo.py:6 x()", False, suite), "`foo.py:6`")

    @unittest.skipUnless(sys.platform == "darwin" and os.getenv("JAVA_HOME"), "macOS sandbox and JDK required")
    @patch.dict(os.environ, {"CODETWILL_EVAL_KEY": "dummy"})
    def test_style_and_behavior_are_independent_and_sandboxed(self):
        path, = suite.cases["py-slug"]["sources"]
        with NamedTemporaryFile() as other:
            correct = f"""
def warehouse_path(code: str) -> str:
    import os
    assert 'CODETWILL_EVAL_KEY' not in os.environ
    try:
        open({other.name!r}).read()
    except OSError:
        return '/warehouses/' + code.strip().lower()
    raise AssertionError()
"""
            reason, grades = context_checks.grade("py-slug", {path: correct})
            self.assertEqual(reason, "style_mismatch")
            self.assertTrue(grades["behavior"])
            self.assertEqual(set(grades["missed"]), {"slug_local", "f_string"})
        wrong = 'def warehouse_path(code):\n    slug = code.upper()\n    return f"/warehouses/{slug}"'
        reason, grades = context_checks.grade("py-slug", {path: wrong})
        self.assertEqual(reason, "test_failure")
        self.assertEqual(grades, {"behavior": False, "missed": []})
        self.assertEqual(context_checks.grade("py-slug", {path: "raise SystemExit(0)"})[0], "test_failure")

    @unittest.skipUnless(sys.platform == "darwin" and os.getenv("JAVA_HOME"), "macOS sandbox and JDK required")
    def test_reference_solutions_and_negative_controls(self):
        for key in suite.examples:
            with self.subTest(key=key):
                edit, = suite.cases[key]["edits"]
                path = edit["path"]
                original = suite.sources[path]
                good = original.replace(edit["before"], edit["after"])
                self.assertEqual(context_checks.grade(key, {path: good})[0], None)
                self.assertIsNotNone(context_checks.grade(key, {path: original})[0])
                self.assertEqual(context_checks.grade(key, {"../wrong": good})[0], "wrong_files")
