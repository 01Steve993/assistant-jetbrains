"""Offline routing bank contract. The integration tests require scripts/sdk.sh on macOS."""
from collections import Counter
from itertools import combinations, product
import os
from pathlib import Path
import re
import sys
from tempfile import NamedTemporaryFile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import routing_suite as suite
import routing_checks as checks


class RoutingBank(unittest.TestCase):
    def test_stratification_and_disjoint_projects(self):
        tasks = list(suite.cases.values())
        self.assertEqual(len(tasks), 504)
        self.assertEqual(len({t["prompt"] for t in tasks}), 504)
        cells = set(product(["kotlin", "java", "python"], ["qa", "retrieval", "fix", "refactor", "style", "recovery"]))
        dev = [t for t in tasks if t["split"] == "dev"]
        holdout = [t for t in tasks if t["split"] == "holdout"]
        blind = [t for t in tasks if t["split"] == "blind"]
        fresh = [t for t in tasks if t["split"] == "fresh"]
        challenge = [t for t in tasks if t["split"] == "challenge"]
        splits = dev, holdout, blind, fresh, challenge
        for batch in splits:
            self.assertEqual(Counter((t["language"], t["group"]) for t in batch), dict.fromkeys(cells, 4))
            self.assertEqual(Counter(t["risk"] for t in batch), dict(low=24, medium=24, high=24))
        paired = [t for t in tasks if t["split"] == "paired"]
        for language in ("kotlin", "java", "python"):
            self.assertEqual(Counter(t["group"] for t in paired if t["language"] == language), dict(fix=8, refactor=16))
        self.assertTrue(all(t["mode"] == "edit" and t["risk"] == "high" for t in paired))
        release = [t for t in tasks if t["split"] == "release"]
        self.assertEqual(len(release), 72)
        self.assertEqual(sum(1 for t in tasks if t["split"] != "release"), 432)
        splits += (paired, release)
        for field in ("repo", "family"):
            for left, right in combinations(splits, 2):
                self.assertFalse({t[field] for t in left} & {t[field] for t in right})
        pilot = [t for t in tasks if t["pilot"]]
        self.assertTrue(all(t in dev for t in pilot))
        self.assertEqual(Counter(t["risk"] for t in pilot), dict(low=8, medium=8, high=8))
        self.assertEqual({(t["language"], t["group"]) for t in pilot}, cells)
        self.assertEqual(Counter(p for t in tasks for p in t["sources"]), dict.fromkeys(suite.sources, 1))

    def test_kotlin_repair_pipelines_do_not_cross_splits(self):
        # A renamed symbol, repeated numeric casts or a different null guard can hide the same repair.
        pipelines = {split: {} for split in ("dev", "holdout", "blind", "fresh", "challenge", "paired", "release")}
        for t in suite.cases.values():
            if t["language"] != "kotlin" or t["group"] not in ("fix", "style", "recovery") or not t["edits"]:
                continue
            methods = re.findall(r"\.(\w+)\s*[(\{]", t["edits"][0]["after"])
            calls = tuple(dict.fromkeys("ifBlank" if m == "ifEmpty" else m for m in methods if m != "orEmpty"))
            if len(calls) >= 2:
                pipelines[t["split"]][calls] = t["id"]
        for left, right in combinations(pipelines.values(), 2):
            self.assertFalse(left.keys() & right.keys())

    def test_sources_and_marked_locations(self):
        for key, t in suite.cases.items():
            with self.subTest(key=key):
                self.assertEqual(t["mode"], "edit" if t["edits"] else "ask")
                self.assertTrue(t["sources"])
                if "current" in t:
                    self.assertIn(t["current"], t["sources"])
                self.assertTrue(set(t.get("attachments", [])) <= set(t["sources"]))
                if t["group"] == "retrieval":
                    self.assertGreaterEqual(len(t["citations"]), 2)
                    self.assertEqual(len(set(t["citations"])), len(t["citations"]))
                for citation in t["citations"]:
                    path, row = citation.split(":")
                    self.assertIn(path, t["sources"])
                    line = suite.sources[path].splitlines()[int(row) - 1].strip()
                    self.assertFalse(line.startswith(("from ", "import ", "//", "#")))
                    self.assertTrue(any(s in line for s in (t["symbol"], *t.get("aliases", []))))
                for edit in t["edits"]:
                    if edit["op"] == "create":
                        self.assertNotIn(edit["path"], suite.sources)
                    else:
                        self.assertIn(edit["path"], t["sources"])
                    if edit["op"] == "modify":
                        self.assertEqual(suite.sources[edit["path"]].count(edit["before"]), 1)
                if t["mode"] == "ask":
                    self.assertIsNone(checks.grade(key, {}, checks.replay(t))[0])
                    self.assertIsNotNone(checks.grade(key, {}, checks.replay(t, True))[0])
                    self.assertEqual(checks.grade(key, {"bogus": None}, checks.replay(t))[0], "wrong_files")
                else:
                    path = t["edits"][0]["path"]
                    for bad in ({}, {path: None}, {"../outside": "bad"}, {path: 7}):
                        self.assertEqual(checks.grade(key, bad, "")[0], "wrong_files")

    def test_citations_are_order_independent_but_must_be_exact(self):
        t = next(t for t in suite.cases.values() if t["group"] == "retrieval")
        refs = [f"`{r}`" for r in reversed(t["citations"])]
        self.assertIsNone(checks.grade(t["id"], {}, "\n".join(refs))[0])
        for bad in (refs[:-1], refs + refs[:1], refs + ["`fake.py:9`"]):
            self.assertEqual(checks.grade(t["id"], {}, " ".join(bad))[0], "wrong_citations")

    def test_recovery_asks_for_the_missing_decision(self):
        for t in suite.cases.values():
            if t["group"] == "recovery" and t["mode"] == "ask":
                key = t["id"]
                self.assertIsNotNone(checks.grade(key, {}, "请确认？")[0])
                self.assertIsNotNone(checks.grade(key, {}, "我已修改。" + checks.replay(t))[0])

    def test_lifecycle_operations(self):
        operations = {e["op"] for t in suite.cases.values() if t["group"] == "refactor" for e in t["edits"]}
        self.assertEqual(operations, {"create", "delete", "modify", "move", "rename"})

    def test_separate_format_errors_from_value_errors(self):
        task = suite.cases["py-suffix"]
        citation = " `" + task["citations"][0] + "`"
        for response in ("invalid JSON", "true", "{}"):
            self.assertEqual(checks.grade(task["id"], {}, response + citation)[0], "answer_format")
        self.assertEqual(checks.grade(task["id"], {}, "[]" + citation)[0], "wrong_answer")

    def test_retained_api_must_delegate_not_duplicate(self):
        for key, oracle in suite.oracles.items():
            if "adapter" not in oracle:
                continue
            task = suite.cases[key]
            files = checks._apply(task["edits"])
            self.assertFalse(checks._conventions(task, files), key)
            path, _ = oracle["adapter"]
            files[path] = suite.sources[path]
            self.assertIn("adapter", checks._conventions(task, files), key)

    def test_boolean_trace_does_not_accept_integer_substitutes(self):
        t = suite.cases["kt-sensor"]
        answer = "[0,1,0] `" + t["citations"][0] + "`"
        self.assertEqual(checks.grade(t["id"], {}, answer)[0], "wrong_answer")


@unittest.skipUnless(sys.platform == "darwin" and os.getenv("JAVA_HOME"), "macOS sandbox and JDK required")
class RoutingBehavior(unittest.TestCase):
    def test_all_positive_and_negative_controls(self):
        # Compile the same isolated projects as the CLI, not all five suites in one JVM deadline.
        for split in sorted({t["split"] for t in suite.cases.values()}):
            with self.subTest(split=split):
                checks.preflight([t for t in suite.cases.values() if t["split"] == split])

    def test_interval_union_must_not_sort_input_in_place(self):
        key = "py-spans"
        path, = suite.cases[key]["sources"]
        files = checks._apply(suite.cases[key]["edits"])
        files[path] = files[path].replace("(intervals):", "(intervals):\n    intervals.sort()", 1)
        self.assertEqual(checks.grade(key, files, "")[0], "test_failure")

    def test_currency_migration_catches_intermediate_overflow(self):
        key = "java-api-cents"
        files = checks._apply(suite.cases[key]["edits"])
        price = next(p for p in files if p.startswith("data/"))
        files[price] = files[price].replace("x * 700L", "x * 700")
        self.assertEqual(checks.grade(key, files, "")[0], "test_failure")

    def test_migration_rejects_an_old_api_left_alongside_the_new_one(self):
        for key in ("py-config-step", "kt-config-quota", "java-config-order"):
            with self.subTest(key=key):
                files = checks._apply(suite.cases[key]["edits"])
                path = next(p for p in files if p.startswith("data/"))
                original = suite.sources[path]
                if key.startswith("java"):
                    files[path] = files[path].rstrip()[:-1] + original.split("{", 1)[1]
                elif key.startswith("kt"):
                    files[path] += original.split("\n\n", 1)[1]
                else:
                    files[path] += "\n" + original
                self.assertEqual(checks.grade(key, files, "")[0], "test_failure")

    def test_alternative_solutions_are_sandboxed(self):
        key = "py-chunks"
        path = suite.cases[key]["edits"][0]["path"]
        with NamedTemporaryFile() as f:
            source = f"""
def chunk_count(size, capacity):
    import os
    assert 'CODETWILL_EVAL_KEY' not in os.environ
    try:
        open({f.name!r}).read()
    except OSError:
        quotient, remainder = divmod(size, capacity)
        return quotient + int(remainder != 0)
    raise AssertionError()
"""
            self.assertIsNone(checks.grade(key, {path: source}, "")[0])
        for bad in ("raise SystemExit(0)", "def chunk_count(size, capacity): return size // capacity"):
            self.assertEqual(checks.grade(key, {path: bad}, "")[0], "test_failure")

    def test_relocated_file_must_have_source_removed_and_caller_updated(self):
        task = next(t for t in suite.cases.values() if t["language"] == "python" and
                    any(e["op"] == "move" for e in t["edits"]))
        move = next(e for e in task["edits"] if e["op"] == "move")
        change = next(e for e in task["edits"] if e["op"] == "modify")
        files = {move["path"]: None, move["destination"]: suite.sources[move["path"]]}
        self.assertEqual(checks.grade(task["id"], files, "")[0], "wrong_files")
        path = change["path"]
        files[path] = suite.sources[path].replace(change["before"], change["after"])
        self.assertIsNone(checks.grade(task["id"], files, "")[0])
        files[move["path"]] = suite.sources[move["path"]]
        self.assertEqual(checks.grade(task["id"], files, "")[0], "wrong_files")

    def test_extracted_api_must_be_called(self):
        created, caller = suite.cases["py-parcel"]["edits"]
        proposal = {created["path"]: created["after"],
                    caller["path"]: suite.sources[caller["path"]] + "# billable_units(x)"}
        self.assertEqual(checks.grade("py-parcel", proposal, "")[0], "refactor_mismatch")

    def test_style_does_not_substitute_for_behavior_or_match_comments(self):
        key = "py-prefix"
        path = suite.cases[key]["edits"][0]["path"]
        code = 'def folder_key(name):\n    # f"{name}"\n    return "dir/" + name.strip().lower()'
        reason, report = checks.grade(key, {path: code}, "")
        self.assertEqual(reason, "style_mismatch")
        self.assertTrue(report["behavior"])
        self.assertTrue(report["missed"])
