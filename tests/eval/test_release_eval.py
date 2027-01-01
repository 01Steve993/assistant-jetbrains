"""Checks for the single release comparison, without an API key or an IDE."""
from copy import deepcopy
from io import BytesIO, StringIO
import hashlib
import json
import runpy
import shutil
import subprocess
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

scripts = Path(__file__).resolve().parents[2] / "scripts"
sys.path.insert(0, str(scripts))
import eval as runner


def options(*flags):
    with patch.object(sys, "argv", ["eval.py", *flags]):
        return runner.arguments()


validate = runpy.run_path(str(scripts / "compare-evals.py"))["release_pair"]


def version(digest):
    def arm(auto):
        trace = dict(model="b" if auto else "a", effort="DEFAULT",
                     charge=dict(currency="USD", amount=1, source="reported"))
        metrics = dict(cost=1, rounds=1, traces=[trace], risk="LOW", routed=auto,
                       routeReason="cost" if auto else None)
        return dict(strategy="adaptive" if auto else "fixed", model="auto-adaptive" if auto else "a",
                    effort="auto" if auto else "default", cases=[dict(id="x", trial=1, metrics=metrics, passed=True)])

    return dict(suite="standard", planned=["x"], suiteVersion="bank", mode="live", maxRounds=6,
                backend="openrouter", repeat=1, ide="PY", currency="USD", base="service", knownSpend=2,
                catalog=[dict(id="a"), dict(id="b")], evidenceVersion="bundled", pricingVersion="price",
                pluginSha256=digest * 64, zipSha256=digest * 64, runs=[arm(False), arm(True)])


class ReleaseInputs(unittest.TestCase):
    def test_signing_pins_verified_binary_before_key_lookup(self):
        with TemporaryDirectory() as path:
            root = Path(path)
            resources = Path("src/main/resources/META-INF")
            (root / resources).mkdir(parents=True)
            (root / "scripts").mkdir()
            shutil.copy(scripts / "prepare-release.py", root / "scripts")
            jar = BytesIO()
            with ZipFile(jar, "w") as out:
                for name in ["plugin.xml", "pluginIcon.svg", "pluginIcon_dark.svg"]:
                    shutil.copy(scripts.parent / resources / name, root / resources)
                    out.write(root / resources / name, "META-INF/" + name)
                for name in ["LICENSE", "build.gradle.kts"]:
                    shutil.copy(scripts.parent / name, root)
                out.write(root / "LICENSE", "LICENSE")
            version = (root / resources / "plugin.xml").read_text().split("<version>")[1].split("<")[0]
            zip_path = root / "build/distributions" / f"assistant-{version}.zip"
            zip_path.parent.mkdir(parents=True)
            with ZipFile(zip_path, "w") as archive:
                archive.writestr("Assistant/lib/assistant.jar", jar.getvalue())
            evidence = root / "benchmarks" / ("release-" + version.rsplit(".", 1)[0]) / "ide-results.json"
            evidence.parent.mkdir(parents=True)
            digests = dict(zip=hashlib.sha256(zip_path.read_bytes()).hexdigest(),
                           jar=hashlib.sha256(jar.getvalue()).hexdigest())
            for invalid in ["missing", "zip", "jar", None]:
                with self.subTest(invalid=invalid):
                    if invalid != "missing":
                        evidence.write_text(json.dumps(digests if not invalid else {**digests, invalid: "a" * 64}))
                    result = subprocess.run([sys.executable, "-B", "scripts/prepare-release.py"], cwd=root,
                                            env={"CODETWILL_KEY": str(root / "absent.pem"), "HOME": path},
                                            capture_output=True, text=True)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn("fingerprint" if invalid else "Set CODETWILL_KEY", result.stderr)

    def test_paired_versions_require_matching_trials_strategy_and_charges(self):
        old, new = version("a"), version("b")
        validate([old, new])
        new["runs"][0]["cases"][0].update(passed=False, reason="wrong_patch")
        validate([old, new])  # Scored model failure, not an infrastructure fault.
        for change in (dict(ide="AS"), dict(pricingVersion="new"), dict(knownSpend=1),
                       dict(mode="offline"), dict(runs=old["runs"][:1]), dict(stopReason="interrupted"),
                       dict(pluginSha256=old["pluginSha256"])):
            with self.assertRaises(ValueError):
                validate([old, {**new, **change}])
        for field, value in (("routed", False), ("cost", None), ("traces", [])):
            invalid = deepcopy(new)
            invalid["runs"][1]["cases"][0]["metrics"][field] = value
            with self.assertRaises(ValueError):
                validate([old, invalid])
        invalid = deepcopy(new)
        invalid["runs"][0]["cases"][0]["trial"] = 2
        with self.assertRaises(ValueError):
            validate([old, invalid])

    def test_exact_sdk_artifact(self):
        from test_artifact import payload
        with TemporaryDirectory() as tmp:
            dist = Path(tmp) / "baseline.zip"
            jar = BytesIO()
            with ZipFile(jar, "w") as j:
                j.writestr("META-INF/plugin.xml", "<idea-plugin><id>dev.luke.assistant</id></idea-plugin>")
            with ZipFile(dist, "w") as z:
                z.writestr("Assistant/lib/assistant.jar", jar.getvalue())
            self.assertEqual(payload(dist)[0], jar.getvalue())
            with ZipFile(dist, "a") as z:
                z.writestr("Assistant/lib/extra.jar", b"")
            with self.assertRaises(ValueError):
                payload(dist)

    def test_one_fixed_run_even_with_several_auto_candidates(self):
        for name in ("standard", "engineering", "context"):
            args = options("--suite", name, "--compare-auto", "--replay", "scripted", "--replay", "faulty")
            self.assertEqual(args.strategy, ["fixed", "adaptive"])
            self.assertEqual(runner.run_count(args), 2)
            self.assertEqual(args.models, ["scripted", "faulty"])
        self.assertEqual(runner.run_count(options("--replay", "scripted", "--replay", "faulty")), 2)

    def test_no_silent_pool_or_calibration_changes(self):
        for invalid in ([], ["--strategy", "risk"], ["--suite", "routing", "--split", "paired"],
                        ["--live", "openrouter", "--model", "one"], ["--live", "openai", "--model", "a,b"],
                        ["--live", "openrouter", "--model", "a,b", "--effort", "max"]):
            with self.assertRaises(SystemExit), patch("sys.stderr", new=StringIO()):
                options("--compare-auto", *invalid)

    def test_incomplete_or_unbilled_is_never_green(self):
        case = {"passed": True, "metrics": {"rounds": 1, "cost": 0.01}}
        data = dict(mode="live", planned=["x"], runs=[dict(cases=[dict(case, id="x")])])
        self.assertEqual(runner.result_status(data), 0)
        for change in (dict(runs=[]), dict(stopReason="budget_limit"), dict(stopReason="runner_error"),
                       dict(planned=["x", "y"]), dict(runs=[dict(cases=[])]),
                       dict(runs=[dict(cases=[dict(case, id="x", metrics={"rounds": 1})])])):
            self.assertNotEqual(runner.result_status({**data, **change}), 0)

    def test_release_is_whole_default_comparison_under_one_catalog(self):
        flags = ["--suite", "routing", "--split", "release", "--compare-auto", "--replay", "scripted",
                 "--replay", "mirror", "--parallel", "3"]
        args = options(*flags)
        self.assertEqual(runner.run_count(args), 2)
        self.assertEqual(args.strategy, ["fixed", "adaptive"])
        self.assertEqual(options("--suite", "context", *flags[4:]).parallel, 3)
        for extra in (["--case", "py-columns"], ["--strategy", "risk"], ["--repeat", "2"], ["--max-rounds", "4"]):
            with self.assertRaises(SystemExit), patch("sys.stderr", new=StringIO()):
                options(*flags, *extra)
        with self.assertRaises(SystemExit), patch("sys.stderr", new=StringIO()):
            options(*flags[:5], "--live", "openrouter", "--model", "a,b", "--budget", "1")

    def test_evidence_requires_delivered_line_not_just_a_filename(self):
        import json
        import routing_suite as bank
        from routing_checks import replay
        t = bank.cases["py-decorated-jobs"]
        with TemporaryDirectory() as root:
            f = Path(root) / "candidate.json"
            for citations in ([], t["citations"][:-1], t["citations"]):
                f.write_text(json.dumps(dict(files={}, answer=replay(t), sources=t["sources"], locations=citations)))
                reason, evidence = runner.grade_routing(f, t["id"])
                self.assertEqual(reason, None if citations == t["citations"] else "missing_line")
                self.assertEqual(evidence["coveredLines"], sorted(citations))


if __name__ == "__main__":
    unittest.main()
