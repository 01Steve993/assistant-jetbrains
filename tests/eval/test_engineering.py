"""Exercise the real compiler and hidden tests without starting the IDE or accessing an API."""
import os
from pathlib import Path
import sys
from tempfile import NamedTemporaryFile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import engineering as suite
from java_checks import check_candidate


@unittest.skipUnless(sys.platform == "darwin" and os.getenv("JAVA_HOME"), "macOS and a JDK required")
class EngineeringChecks(unittest.TestCase):
    def test_all_fixtures_catch_original_bug_and_accept_solution(self):
        self.assertEqual(len(suite.cases), 12)
        for key, task in suite.cases.items():
            with self.subTest(key=key):
                base = {p: suite.sources[p] for p in task["sources"]}
                self.assertIn(check_candidate(key, base), ("compile_error", "test_failure"))
                for edit in task["edits"]:
                    path = edit["path"]
                    self.assertEqual(base[path].count(edit["before"]), 1)
                    base[path] = base[path].replace(edit["before"], edit["after"])
                self.assertIsNone(check_candidate(key, base))

    def test_distinguishes_compile_failure_from_wrong_result(self):
        file = "billing/CalendarPlan.java"
        original = suite.sources[file]
        self.assertEqual(check_candidate("billing-anchor", {file: "!"}), "compile_error")
        self.assertEqual(check_candidate("billing-anchor", {file: original}), "test_failure")
        self.assertEqual(check_candidate("billing-anchor", {"../Other.java": original}), "wrong_files")

    def test_exit_without_assertions_does_not_pass(self):
        file = "billing/CalendarPlan.java"
        source = suite.sources[file].replace("return ", "System.exit(0); return ", 1)
        self.assertEqual(check_candidate("billing-anchor", {file: source}), "test_failure")

    @patch.dict(os.environ, {"CODETWILL_EVAL_KEY": "synthetic"})
    def test_alternative_solution_runs_without_credentials_or_host_file_access(self):
        file = "billing/CalendarPlan.java"
        with NamedTemporaryFile() as outside:
            solution = """
                if (System.getenv("CODETWILL_EVAL_KEY") != null) throw new AssertionError();
                try {
                    java.nio.file.Files.readString(java.nio.file.Path.of("%s"));
                    throw new AssertionError();
                } catch (java.io.IOException denied) {}
                if (anchorDay <= 0 || anchorDay > 31) throw new IllegalArgumentException();
                var month = java.time.YearMonth.from(current).plusMonths(1);
                return month.atDay(Math.min(anchorDay, month.lengthOfMonth()));
            """ % Path(outside.name).resolve()
            source = suite.sources[file].replace("return current.plusMonths(1);", solution)
            self.assertIsNone(check_candidate("billing-anchor", {file: source}))
