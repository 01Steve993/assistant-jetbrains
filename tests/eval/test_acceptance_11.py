"""Offline checks for the 1.1 regression protocol. No credentials, network or model calls."""
from copy import deepcopy
from decimal import Decimal
from io import BytesIO, StringIO
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import acceptance as campaign
import acceptance_report as report
import eval as runner
from release_eval import inventory, routing_suite, save, sha


def sample_zip(file, *, corrupt_direct=False):
    jar = BytesIO()
    with ZipFile(jar, "w") as bundle:
        bundle.writestr("META-INF/plugin.xml", "<idea-plugin><id>dev.luke.assistant</id><version>1.1.0</version></idea-plugin>")
        bundle.write("src/main/resources/routing-v1.json", "routing-v1.json")
        if corrupt_direct:
            bundle.writestr("routing-direct-v1.json", "{}")
        else:
            bundle.write("src/main/resources/routing-direct-v1.json", "routing-direct-v1.json")
    with ZipFile(file, "w") as archive:
        archive.writestr("Assistant/lib/assistant.jar", jar.getvalue())


def catalogs():
    snapshots = {}
    for service, models in campaign.POOLS.items():
        members = [dict(id=model, inputs=["text"], parameters=["tools"], context=32768, outputLimit=16384,
                        efforts=["LOW", "MEDIUM", "HIGH"], rates=dict(input=1, output=2, cachedInput=0.5))
                   for model in models]
        snapshots[service] = dict(base=runner.MATRIX_BASES[service], catalog=members)
    return snapshots


class Freeze(unittest.TestCase):
    def setUp(self):
        host = patch.object(campaign, "environment", return_value={"ide": "PY-offline"})
        host.start()
        self.addCleanup(host.stop)
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.base = Path(root.name)
        self.zip = self.base / "plugin.zip"
        sample_zip(self.zip)

    def test_protocol_locks_previously_used_questions_and_excludes_development(self):
        manifest = campaign.manifest(self.zip, "dry", 2)
        self.assertEqual(manifest["tasks"], inventory()["release"])
        self.assertEqual(manifest["logicalAttempts"], 1296)
        self.assertEqual(manifest["maxRounds"], 6)
        self.assertEqual(manifest["mode"], "offline")
        self.assertEqual(manifest["artifact"]["zipSha256"], sha(self.zip.read_bytes()))
        self.assertEqual(len(set((b["backend"], b["trial"]) for b in manifest["blocks"])), 9)
        self.assertEqual([sum(t["language"] == lang for t in manifest["tasks"])
                          for lang in ("java", "kotlin", "python")], [24] * 3)
        self.assertFalse({t["id"] for t in manifest["tasks"]} &
                         {k for k, t in routing_suite.cases.items() if t["split"] == "dev"})
        self.assertNotIn("prompt", json.dumps(manifest["tasks"]))
        self.assertEqual(manifest["fixed"]["deepseek"], ["deepseek-v4-pro", "high"])
        self.assertEqual(manifest["fixed"]["openai"], ["gpt-5.3-codex", "medium"])
        self.assertEqual(manifest["fixed"]["openrouter"], ["moonshotai/kimi-k3.2-flash", "default"])
        case = routing_suite.cases[manifest["tasks"][0]["id"]]
        with patch.dict(case, prompt="changed"), self.assertRaises(ValueError):
            campaign.manifest(self.zip, "wrong", 2)

    def test_rejects_unreviewed_direct_profile(self):
        self.assertEqual(campaign.artifact(self.zip)["directPolicy"],
                         sha(Path("src/main/resources/routing-direct-v1.json").read_bytes()))
        sample_zip(self.zip, corrupt_direct=True)
        with self.assertRaises(ValueError):
            campaign.artifact(self.zip)

    def test_no_implicit_credentials_retest_or_switch_from_offline_to_live(self):
        root = self.base / "live"
        root.mkdir()
        frozen = campaign.manifest(self.zip, root.name, 2, catalogs(), "20")
        save(root / "manifest.json", frozen)
        fingerprint = sha((root / "manifest.json").read_bytes())
        with patch.object(runner, "run") as run, patch.object(runner, "catalog") as lookup:
            for confirm, budget in ((None, None), (fingerprint, "19"), ("0" * 64, "20")):
                with self.assertRaises(ValueError):
                    campaign.execute(root, self.zip, confirm, budget)
            save(root / "started.json", {})
            with self.assertRaises(ValueError):
                campaign.execute(root, self.zip, fingerprint, "20")
            run.assert_not_called()
            lookup.assert_not_called()

    def test_catalogs_require_same_service_models_capability_and_billing(self):
        for field, value in [("id", "other"), ("specialty", "voice"), ("publicCatalog", True),
                             ("efforts", ["LOW"]), ("parameters", []), ("rates", {}), ("rates", {"input": 0})]:
            wrong = catalogs()
            wrong["openai"]["catalog"][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                campaign.manifest(self.zip, "wrong", 2, wrong, "20")
        wrong = catalogs()
        wrong["deepseek"]["base"] = "https://example.invalid"
        with self.assertRaises(ValueError):
            campaign.manifest(self.zip, "wrong", 2, wrong, "20")

    def test_legacy_comparison_still_forbids_direct_or_effort_overrides(self):
        for backend, flags in [("deepseek", []), ("openai", []), ("openrouter", ["--effort", "high"])]:
            with self.subTest(backend=backend), patch("sys.stderr", new=StringIO()), self.assertRaises(SystemExit):
                runner.arguments(["--suite", "routing", "--split", "release", "--compare-auto",
                                  "--live", backend, "--model", "a,b", "--budget", "1",
                                  "--catalog-lock", "file.json", *flags])


class Settlement(unittest.TestCase):
    def test_both_risk_strata_and_passed_attempts_count_toward_quality(self):
        a = dict(overall=dict(passed=190, majority=66, stable=60, costPerSuccess=1),
                 high=dict(passed=90, majority=31, stable=28), latency=dict(total=100))
        b = dict(a, overall=dict(a["overall"], costPerSuccess=0.90), latency=dict(total=120))
        self.assertTrue(report.gate(a, b)["preservesAndSaves"])
        for section, field in (("overall", "passed"), ("high", "passed"), ("overall", "majority"), ("high", "stable")):
            bad = deepcopy(b)
            bad[section][field] -= 1
            self.assertFalse(report.gate(a, bad)["quality"])
        self.assertFalse(report.gate(a, dict(b, latency=dict(total=121)))["preservesAndSaves"])
        b["overall"]["costPerSuccess"] = None
        self.assertIsNone(report.gate(a, b)["preservesAndSaves"])
        self.assertIsNone(report.gate(a, b)["savingsFraction"])

    def test_shared_prefix_only_for_observed_switch_bills_suffix_once(self):
        def attempt(models, passed, reused):
            traces = [dict(model=m, effort="LOW", offsetMs=i, outputLimit=100, finished=True,
                           charge=dict(amount=Decimal("0.2"), currency="USD", source="reported"),
                           tools=[]) for i, m in enumerate(models)]
            traces[0]["issue"] = traces[1]["issue"] = "EDIT_FORMAT"
            if models.endswith("b"):
                traces[2]["upgrade"] = "EDIT_FORMAT"
            return dict(id="case", trial=1, passed=passed, proof=dict(first=1, reused=reused, digests=[m*64 for m in models]),
                        metrics=dict(traces=traces, rounds=3, risk="HIGH", cost=Decimal("0.6")))
        switched, kept = attempt("aab", True, 0), attempt("aaa", False, 2)
        self.assertEqual(report.branch(switched, kept), dict(rescued=True, lost=False, reused=2,
                         keepUSD=Decimal("0.2"), switchUSD=Decimal("0.2")))
        switched["passed"], kept["passed"] = False, True
        self.assertTrue(report.branch(switched, kept)["lost"])
        with self.assertRaises(ValueError):
            report.branch(kept, kept)
        kept["proof"]["digests"][0] = "c" * 64
        with self.assertRaises(ValueError):
            report.branch(switched, kept)


def sample_block(lock, fingerprint, n, allowance):
    """Synthetic receipts for parser tests only. No outcomes come from a provider."""
    block = lock["blocks"][n]
    live = lock["mode"] == "live"
    service = block["backend"]
    if live:
        snapshot = lock["candidates"][service]
        manual, level = lock["fixed"][service]
        source = "reported" if service == "openrouter" else "reference"
    else:
        snapshot = dict(base="loopback", catalog=[dict(id=m, efforts=["DEFAULT"]) for m in lock["replay"]])
        manual, level, source = lock["replay"][0], "default", "simulated"
    runs = [dict(strategy="fixed", model=manual, effort=level, cases=[]),
            dict(strategy="adaptive", model="auto-adaptive", effort="auto", cases=[])]
    for i, run in enumerate(runs):
        for item in lock["tasks"]:
            task = routing_suite.cases[item["id"]]
            model = snapshot["catalog"][i]["id"]
            effort = ("LOW" if live else "DEFAULT") if i else level.upper()
            trace = dict(model=model, effort=effort, finished=True, tools=[], offsetMs=0, durationMs=10,
                         usage=dict(input=500, output=100, cachedInput=100), kind="INITIAL",
                         charge=dict(amount=0.00065, currency="USD", source=source))
            metrics = dict(outcome="completed" if task["mode"] == "ask" else "proposed", routed=bool(i), kind=item["group"],
                           rounds=1, durationMs=15, risk="HIGH", toolCalls=0, duplicates=0, cost=0.00065, traces=[trace])
            row = {key: task[key] for key in ("id", "language", "risk", "group", "family")}
            row.update(trial=1, passed=True, metrics=metrics, requestDigests=["f"*64])
            if i:
                metrics["routeReason"] = "fixture"
                row["proof"] = dict(reused=0, digests=["a"*64])
            if task["mode"] == "ask":
                row.update(checks=dict(citations=True, array=True, values=True), sourceCoverage=1,
                           coveredLines=sorted(task["citations"]))
            else:
                row.update(checks=dict(behavior=True, missed=[]))
            run["cases"].append(row)
    return dict(suite="routing", suiteVersion=lock["suiteVersion"], protocol=lock["protocol"], mode=lock["mode"], split="release", manifest=fingerprint,
                maxRounds=6, repeat=1, planned=[t["id"] for t in lock["tasks"]], runs=runs, branches=[],
                backend=service if live else "scripted", currency="USD", parallel=lock["parallel"], **snapshot,
                knownSpend=0.0936, budget=float(allowance), comparisonTrial=block["trial"], evidenceVersion="bundled",
                ide=lock["environment"]["ide"], zipSha256=lock["artifact"]["zipSha256"],
                pluginSha256=lock["artifact"]["pluginSha256"])


class Ledger(unittest.TestCase):
    def setUp(self):
        host = patch.object(campaign, "environment", return_value={"ide": "PY-offline"})
        host.start()
        self.addCleanup(host.stop)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.zip = self.root / "plugin.zip"
        sample_zip(self.zip)

    def test_end_to_end_1296_synthetic_attempts_never_pass_real_gates(self):
        lock = campaign.manifest(self.zip, self.root.name, 2)
        save(self.root / "manifest.json", lock)
        fingerprint = sha((self.root / "manifest.json").read_bytes())
        save(self.root / "started.json", dict(manifest=fingerprint))
        spent = Decimal(0)
        for n, block in enumerate(lock["blocks"]):
            data = sample_block(lock, fingerprint, n, Decimal(100)-spent)
            task = next(t for t in lock["tasks"] if t["risk"] == "high" and t["group"] == "fix")
            if n == 0:
                failed = next(r for r in data["runs"][1]["cases"] if r["id"] == task["id"])
                failed.update(passed=False, reason="test_failure", checks=dict(behavior=False, missed=[]))
            dest = self.root / f"{n:02}.json"
            save(dest, data)
            spent += Decimal(str(data["knownSpend"]))
            save(self.root / f"{n:02}.receipt.json", dict(cumulativeUSD=str(spent), digest=sha(dest.read_bytes())))
        save(self.root / "stopped.json", dict(completed=9, settledBlocksUSD=str(spent), totalUSD=str(spent)))
        summary = report.audit(self.root, lock, fingerprint)
        self.assertEqual(summary["logicalAttempts"], 1296)
        for data in summary["families"].values():
            self.assertIsNone(data["measuredGate"])
            self.assertIsNone(data["switches"]["rescued"])
            self.assertEqual(data["switches"]["eligibleFirstErrors"], 0)
            self.assertEqual(data["fixed"]["overall"]["attempts"], 216)
            self.assertEqual(data["fixed"]["high"]["attempts"], 108)
            self.assertEqual(set(data["pairedByLanguage"]), {"java", "kotlin", "python"})
            self.assertEqual(data["auto"]["breakdown"]["kotlin"]["attempts"], 72)
            self.assertEqual(data["auto"]["breakdown"]["java"]["p95Ms"], 15)
        one = summary["families"]["deepseek"]
        self.assertEqual((one["auto"]["high"]["passed"], one["auto"]["high"]["majority"],
                          one["auto"]["high"]["stable"]), (107, 36, 35))
        self.assertEqual(len(one["paired"]["high_rate"]["interval95"]), 2)
        (self.root / "00.json").write_bytes((self.root / "00.json").read_bytes()+b" ")
        with self.assertRaises(ValueError):
            report.audit(self.root, lock, fingerprint)

    def test_direct_fees_manual_override_stale_inputs_partial_grades_and_history(self):
        lock = campaign.manifest(self.zip, self.root.name, 2, catalogs(), "20")
        full = sample_block(lock, "trial", 0, 20)
        def validate(row):
            path = self.root / "receipt.json"
            path.write_text(json.dumps(row))
            return report.validate(lock, "trial", 0, path, Decimal("20"))
        validate(full)
        for field, value in [("stopReason", "cancelled"), ("knownSpend", None), ("base", "loopback"),
                             ("manifest", "historical"), ("budget", 100), ("comparisonTrial", 2)]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                validate(dict(full, **{field: value}))
        for field, value in [("effort", "LOW"), ("model", "deepseek-flash"),
                             ("usage", None), ("charge", None), ("issue", "STREAM_ERROR")]:
            bad = deepcopy(full)
            bad["runs"][0]["cases"][0]["metrics"]["traces"][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                validate(bad)
        for field, value in [("checks", {}), ("trial", 2), ("requestDigests", []), ("risk", "unknown")]:
            bad = deepcopy(full)
            bad["runs"][0]["cases"][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                validate(bad)
        bad = deepcopy(full)
        bad["runs"][0]["cases"].pop()
        with self.assertRaises(ValueError):
            validate(bad)

    def test_default_effort_is_implicit_only_for_openrouter(self):
        lock = campaign.manifest(self.zip, self.root.name, 2, catalogs(), "20")
        for block in (0, 3, 6):
            data = sample_block(lock, "trial", block, 20)
            data["runs"][1]["cases"][0]["metrics"]["traces"][0]["effort"] = "DEFAULT"
            path = self.root / "effort.json"
            path.write_text(json.dumps(data))
            if block == 6:
                report.validate(lock, "trial", block, path, Decimal("20"))
            else:
                with self.assertRaises(ValueError):
                    report.validate(lock, "trial", block, path, Decimal("20"))

    def test_full_branch_accounting_detects_missing_branch_extra_cost_and_unmatched_prefix(self):
        lock = campaign.manifest(self.zip, self.root.name, 2, catalogs(), "20")
        sample = sample_block(lock, "trial", 6, 20)
        switched = sample["runs"][1]["cases"][0]
        metrics = switched["metrics"]
        traces = [deepcopy(metrics["traces"][0]) for _ in range(3)]
        metrics.update(traces=traces, rounds=3, cost=0.00195)
        traces[0]["issue"] = traces[1]["issue"] = "TOOL_BATCH"
        traces[0]["upgradeEligible"] = traces[1]["upgradeEligible"] = True
        switched["requestDigests"] *= 3
        switched["proof"].update(first=1, digests=["a"*64, "b"*64, "c"*64])
        keep = deepcopy(switched)
        keep.update(passed=False, reason="incomplete", requestDigests=["d"*64])
        keep.pop("checks")
        keep["proof"]["reused"] = 2
        keep["metrics"]["outcome"] = "invalid_tool"
        sample["branches"] = [keep]
        traces[2].update(upgrade="TOOL_BATCH", model=campaign.POOLS["openrouter"][0])
        sample["knownSpend"] = 0.09555  # original + 2 main requests + 1 new keep request
        def validate():
            path = self.root / "with-branch.json"
            path.write_text(json.dumps(sample))
            return report.validate(lock, "trial", 6, path, Decimal("20"))
        self.assertTrue(validate()["forks"][switched["id"]]["rescued"])
        traces[0]["upgradeEligible"] = False
        with self.assertRaises(ValueError):
            validate()
        traces[0]["upgradeEligible"] = True
        sample["knownSpend"] = 0.09685
        with self.assertRaises(ValueError):
            validate()
        sample["knownSpend"] = 0.09555
        keep["proof"]["digests"][0] = "e"*64
        with self.assertRaises(ValueError):
            validate()
        sample["branches"] = []
        with self.assertRaises(ValueError):
            validate()

    def test_stopped_block_is_final_never_releases_or_retries(self):
        name = self.root.name
        run = self.root / name
        run.mkdir()
        lock = campaign.manifest(self.zip, name, 2, catalogs(), "20")
        save(run / "manifest.json", lock)
        fingerprint = sha((run / "manifest.json").read_bytes())
        jar = self.root / "plugin.jar"
        with ZipFile(self.zip) as package:
            jar.write_bytes(package.read("Assistant/lib/assistant.jar"))
        env = dict(CODETWILL_TEST_JAR=str(jar), CODETWILL_TEST_SHA=sha(self.zip.read_bytes()))
        for family in campaign.POOLS:
            env[f"CODETWILL_ACCEPTANCE_{family.upper()}_KEY"] = "synthetic-" + family
        def snapshot(env, props):
            backend = props[0].split("=")[1]
            self.assertEqual(env["CODETWILL_EVAL_KEY"], "synthetic-" + backend)
            self.assertFalse(any(key.startswith("CODETWILL_ACCEPTANCE_") for key in env))
            catalog = lock["candidates"][backend]
            return [dict(id=m["id"], features=m, base=catalog["base"]) for m in catalog["catalog"]]
        partial = sample_block(lock, fingerprint, 0, 20)
        partial.update(stopReason="service_interrupted")
        with patch.dict("os.environ", env, clear=True), patch.object(runner, "catalog", side_effect=snapshot) as lookup, \
                patch.object(runner, "run", return_value=partial) as invoke, patch.object(campaign, "BASE", self.root):
            with self.assertRaises(ValueError):
                campaign.execute(run, self.zip, fingerprint, "20")
            self.assertEqual(lookup.call_count, 3)
            self.assertIsNone(json.loads((run / "stopped.json").read_bytes())["totalUSD"])
            self.assertFalse((run / "summary.json").exists())
            with self.assertRaises(ValueError):
                campaign.execute(run, self.zip, fingerprint, "20")
            self.assertEqual(invoke.call_count, 1)
            self.assertEqual(invoke.call_args.args[0].effort, "high")
