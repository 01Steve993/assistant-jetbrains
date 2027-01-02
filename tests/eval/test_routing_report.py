"""Reject comparisons that could turn an incomplete, leaked or simulated run into a claim."""
import gzip
import json
import sys
import unittest
from copy import deepcopy
from decimal import Decimal
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import eval as runner
import routing_report as rr
import routing_suite


def sample(i, trial, ok, risk="high", cost="0.1"):
    metrics = dict(rounds=1, cost=Decimal(cost), durationMs=500, firstTokenMs=10, firstVisibleMs=100,
                   traces=[dict(model="test", effort="DEFAULT", tools=[], usage=dict(input=32, output=16))])
    return dict(id=str(i), group="fix", trial=trial, passed=ok, risk=risk, family=str(i), metrics=metrics)


def batch(split="dev", repeat=1, models=("model-a", "model-b")):
    """Synthetic records for exercising the live-report gates, never sent to a provider."""
    tasks = [t for t in routing_suite.cases.values() if t["split"] == split]
    groups = [(name, "fixed") for name in models]
    if split in ("holdout", "blind"):
        groups.extend(("auto-" + s, s) for s in ("legacy", "risk", "adaptive"))
    if split == "blind":
        groups.extend(("auto-" + s, s) for s in ("before_risk", "before"))
    runs = []
    for name, strategy in groups:
        cases = []
        for t in tasks:
            for trial in range(1, repeat + 1):
                c = sample(t["id"], trial, True, cost="0.08" if strategy == "adaptive" else "0.1")
                c.update(group=t["group"], family=t["family"], language=t["language"], risk=t["risk"])
                m = c["metrics"]
                m["outcome"] = "proposed" if t["mode"] == "edit" else "completed"
                model = name if strategy == "fixed" else models[0]
                m["traces"][0].update(model=model, charge=dict(currency="USD", amount=m["cost"], source="reported"))
                cases.append(c)
        runs.append(dict(model=name, strategy=strategy, effort="default", cases=cases))
    return dict(runs=runs, mode="live", split=split, planned=[t["id"] for t in tasks], repeat=repeat, maxRounds=6,
                backend="openrouter", base="https://openrouter.ai/api/v1",
                evidenceVersion="bundled" if split == "dev" else "frozen",
                suiteVersion="suite", protocol="suite-code", pluginSha256="plugin", pricingVersion="price",
                currency="USD", catalog=[dict(id=name) for name in models])


class RoutingReport(unittest.TestCase):
    def setUp(self):
        self.records = [sample(i, t, t <= i) for i in range(4) for t in (1, 2, 3)]

    def test_attempts_and_questions_are_different_units(self):
        s = rr.aggregate(self.records, 3)
        self.assertEqual(s["majority"], {"2", "3"})
        self.assertEqual(s["stable"], {"3"})
        self.assertEqual(s["successes"], 6)
        self.assertEqual(s["unit"], Decimal("0.2"))
        self.assertIsNone(rr.aggregate(self.records[:2], 3)["unit"])
        del self.records[1]["metrics"]["cost"]
        self.assertIsNone(rr.aggregate(self.records, 3)["unit"])

    def test_interrupted_or_unrepeatable(self):
        for report in [dict(mode="offline"), dict(mode="live", split="pilot"),
                       dict(mode="live", split="holdout"), dict(mode="live", split="dev", stopReason="interrupted")]:
            with self.assertRaises(ValueError):
                rr.evidence(report)

    def test_gates(self):
        s = rr.aggregate(self.records, 3)
        faster = dict(s, unit=Decimal("0.18"))
        self.assertTrue(rr.accept(s, faster))
        for changed in [dict(p95=601), dict(highStable=set()), dict(unit=None), dict(unit=Decimal("0.181")),
                        dict(majority={"1"}), dict(highMajority=set()), dict(stable=set())]:
            self.assertFalse(rr.accept(s, dict(faster, **changed)))

    def test_no_stability_from_one_observation(self):
        s = rr.aggregate([sample(1, 1, True)], 1)
        self.assertIsNone(s["stable"])
        self.assertFalse(rr.accept(s, s))

    def test_upgrade_must_be_once_and_same_pool(self):
        run = dict(model="auto-adaptive", strategy="adaptive")
        m = self.records[0]["metrics"]
        rr.validate_route(run, m, {"test"})
        with self.assertRaises(ValueError):
            rr.validate_route(run, m, {"other"})
        m["traces"].append(dict(model="other", effort="DEFAULT", upgrade="EDIT_ANCHOR"))
        with self.assertRaises(ValueError):
            rr.validate_route(run, m, {"test", "other"})

    def test_complete_dev_contract(self):
        data = batch()
        runs = data["runs"]
        self.assertIn("未满足", rr.render(data))
        profiles = rr.evidence(data)["profiles"]
        self.assertEqual(len(profiles), 12)
        self.assertTrue(all(p["passed"] == 12 and len(p["usages"]) == 12 for p in profiles))
        self.assertTrue(all(not (p.keys() & {"prompt", "answer", "trial", "id"}) for p in profiles))
        with self.assertRaises(ValueError):
            rr.evidence(dict(data, planned=data["planned"][:-1]))
        runs[0]["cases"][0]["metrics"]["cost"] = Decimal("1")
        with self.assertRaises(ValueError):
            rr.render(data)
        del runs[0]["cases"][0]["metrics"]["cost"]
        with self.assertRaises(ValueError):
            rr.evidence(data)

    def test_billed_interruptions_block_calibration_and_comparison(self):
        for outcome, issue in (("request_error", "STREAM_ERROR"), ("request_error", "STREAM_INCOMPLETE"),
                               ("request_error", None), ("cancelled", None), ("error", None), ("incomplete", None)):
            with self.subTest(outcome=outcome, issue=issue):
                dev, holdout = batch(), batch("holdout", 3)
                for data in (dev, holdout):
                    c = data["runs"][0]["cases"][0]
                    c.update(passed=False, reason="service_problem")
                    c["metrics"]["outcome"] = outcome
                    if issue:
                        c["metrics"]["traces"][0]["issue"] = issue
                text = rr.render(holdout)
                self.assertIn("未满足", text)
                self.assertNotIn("达到数值门槛", text)
                self.assertNotIn("费用差", text)
                self.assertIn("reported 21.600000", text)
                with self.assertRaises(ValueError):
                    rr.evidence(dev)

    def test_billed_empty_response_counts_as_model_failure(self):
        for data in (batch(), batch("holdout", 3)):
            c = data["runs"][0]["cases"][0]
            c.update(passed=False, reason="service_problem")
            c["metrics"]["outcome"] = "request_error"
            c["metrics"]["traces"][0]["issue"] = "EMPTY_RESPONSE"
            if data["split"] == "dev":
                p = rr.evidence(data)["profiles"][0]
                self.assertEqual((p["successes"], p["issues"]["EMPTY_RESPONSE"]), (11, 1))
            else:
                self.assertIn("达到数值门槛", rr.render(data))

    def test_holdout_requires_official_ids_labels_and_multiple_candidates(self):
        self.assertIn("达到数值门槛", rr.render(batch("holdout", 3)))
        self.assertIn("未满足", rr.render(batch("holdout", 3, ("model-a",))))
        for field in ("id", "group", "language", "family", "risk"):
            with self.subTest(field=field):
                data = batch("holdout", 3)
                if field == "id":
                    data["planned"][0] = "other"
                for run in data["runs"]:
                    rows = run["cases"]
                    other = next(i for i, c in enumerate(rows) if c[field] != rows[0][field])
                    for c, d in zip(rows[:3], rows[other:other + 3]):
                        if field == "id":
                            c[field] = "other"
                        else:
                            c[field], d[field] = d[field], c[field]
                self.assertIn("未满足", rr.render(data))


class FrozenEvidence(unittest.TestCase):
    def setUp(self):
        data = batch()
        self.protocol = sha256(b"test-protocol")
        dev = self.protocol.copy()
        sources = {p for key in data["planned"] for p in routing_suite.cases[key]["sources"]}
        for name in sorted(sources):
            dev.update(routing_suite.sources[name].encode())
        data.update(protocol=self.protocol.hexdigest(), suiteVersion=dev.hexdigest())
        self.args = SimpleNamespace(live=data["backend"], models=[r["id"] for r in data["catalog"]],
                                    max_rounds=6, effort=None, bank=routing_suite)
        self.proof = rr.evidence(data)

    def check_lock(self, proof):
        return runner.frozen_catalog(proof, self.args, self.protocol, "plugin")

    def matrix(self):
        data = batch(repeat=3)
        data.update(protocol=self.protocol.hexdigest(), suiteVersion=self.proof["suite"], ide="sandbox",
                    matrix={name: ["low", "high"] for name in self.args.models})
        runs = data["runs"]
        data["runs"] = []
        for m, run in zip(data["catalog"], runs):
            m["efforts"] = ["LOW", "HIGH"]
            for level in data["matrix"][m["id"]]:
                arm = dict(deepcopy(run), effort=level)
                for c in arm["cases"]:
                    c["metrics"]["traces"][0]["effort"] = level.upper()
                if level == "high":
                    arm["cases"][0].update(passed=False, reason="wrong_answer")
                data["runs"].append(arm)
        data["knownSpend"] = Decimal("86.4")
        return data

    def test_switches_include_every_new_refactor_and_high_risk_fix_without_results(self):
        selection = runner.switch_cases(list(routing_suite.cases.values()))
        self.assertEqual(len(selection), 18)
        self.assertEqual({t["split"] for t in selection}, {"challenge"})
        self.assertEqual(sum(t["group"] == "refactor" for t in selection), 12)
        self.assertTrue(all(t["risk"] == "high" for t in selection if t["group"] == "fix"))

    def test_fresh_comparison_pins_calibration_and_keeps_all_route_candidates(self):
        evidence = gzip.decompress(Path("benchmarks/routing-v3/calibration.json.gz").read_bytes())
        models = [row["id"] for row in json.loads(evidence)["freeze"]["catalog"]]
        args = SimpleNamespace(models=models, live="openrouter", effort=None, max_rounds=6, input_rate=None)
        lock, matrix = runner.fresh_catalog(evidence, args)
        self.assertEqual([row["id"] for row in lock["catalog"]], models)
        self.assertEqual(matrix, {models[0]: ["max"], models[1]: [], models[2]: ["high"]})
        with self.assertRaises(ValueError):
            runner.fresh_catalog(evidence + b" ", args)
        args.max_rounds = 7
        with self.assertRaises(ValueError):
            runner.fresh_catalog(evidence, args)

    def test_previous_decisions_are_tied_to_the_old_calibration_and_new_prompts(self):
        evidence = gzip.decompress(Path("benchmarks/routing-v3/calibration.json.gz").read_bytes())
        tasks = [t for t in routing_suite.cases.values() if t["split"] == "blind"]
        models = [row["id"] for row in json.loads(evidence)["freeze"]["catalog"]]
        args = SimpleNamespace(models=models, live="openrouter", effort=None, max_rounds=6, input_rate=None)
        lock, payload = runner.previous_policy(evidence, args, tasks)
        baseline = json.loads(payload)
        self.assertEqual(baseline["plugin"], lock["pluginSha256"])
        self.assertEqual(set(baseline["decisions"]), {t["id"] for t in tasks})
        with self.assertRaises(ValueError):
            runner.previous_policy(evidence + b" ", args, tasks)
        with self.assertRaises(ValueError):
            runner.previous_policy(evidence, args, [dict(tasks[0], prompt="changed"), *tasks[1:]])
        args.models.reverse()
        with self.assertRaises(ValueError):
            runner.previous_policy(evidence, args, tasks)

    def test_blind_gate_needs_previous_version_and_matched_arms(self):
        data = batch("blind", 3)
        self.assertIn("未满足", rr.render(data))
        data["baselineVersion"] = rr.BEFORE_SHA
        self.assertIn("达到数值门槛", rr.render(data))
        data["runs"][-1]["cases"][0]["metrics"]["traces"][0]["model"] = "model-b"
        with self.assertRaisesRegex(ValueError, "初选"):
            rr.render(data)
        data["runs"].pop()
        self.assertIn("未满足", rr.render(data))

    def test_matrix_evidence_is_per_effort_and_frozen(self):
        data = self.matrix()
        self.assertIn("model-a @high", rr.render(data))
        proof = rr.evidence(data)
        self.assertEqual(len(proof["profiles"]), 24)
        lock = self.check_lock(proof)
        self.assertEqual(lock["selected"], {"model-a": "low", "model-b": "low"})
        self.assertEqual(lock["best"], "model-a")
        lock["selected"]["model-b"] = "max"
        with self.assertRaises(ValueError):
            self.check_lock(proof)
        with self.assertRaises(ValueError):
            rr.evidence(dict(data, runs=data["runs"][:-1]))
        data["runs"][0]["cases"][0]["metrics"]["traces"][0]["effort"] = "DEFAULT"
        with self.assertRaises(ValueError):
            rr.evidence(data)

    def test_direct_matrices_and_resume_are_bound_to_the_official_service(self):
        for backend, base, key in (("openai", "https://api.openai.com/v1", "compatible"),
                                   ("deepseek", "https://api.deepseek.com", "deepseek")):
            data = self.matrix()
            data.update(backend=backend, base=base)
            self.args.live = backend
            with TemporaryDirectory() as temp:
                path = Path(temp) / "efforts.json"
                path.write_text(json.dumps(data["matrix"]))
                with patch.object(sys, "argv", ["eval.py", "--live", backend, "--suite", "routing",
                        "--split", "dev", "--model", ",".join(self.args.models), "--repeat", "3",
                        "--budget", "1", "--effort-map", str(path), "--resume", "prior.json"]):
                    self.assertEqual(runner.arguments().levels, data["matrix"])
            proof = rr.evidence(data)
            self.assertEqual(self.check_lock(proof)["base"], base)
            self.assertEqual({p["backend"] for p in proof["profiles"]}, {key})
            with self.assertRaises(ValueError):
                rr.evidence(dict(data, base="https://proxy.test/v1"))
            proof["freeze"]["base"] = "https://proxy.test/v1"
            for row in proof["profiles"]:
                row["base"] = proof["freeze"]["base"]
            with self.assertRaises(ValueError):
                self.check_lock(proof)

    def test_resume_reuses_only_matching_paid_attempts(self):
        prior = self.matrix()
        args = SimpleNamespace(models=self.args.models, strategy=["fixed"], levels=prior["matrix"], budget="90", repeat=3)
        tasks = [routing_suite.cases[k] for k in prior["planned"]]
        def resume(**changes):
            return runner.resume_keys(dict(prior, **changes), {"matrix": args.levels, "currency": "USD"}, args, tasks)
        self.assertEqual(len(resume()), 864)
        for change in (dict(knownSpend=Decimal(0)), dict(matrix={}), dict(stopReason="cost_unknown")):
            with self.assertRaises(ValueError):
                resume(**change)
        args.budget = "86.4"
        with self.assertRaises(ValueError):
            resume()
        args.budget = "90"
        prior["runs"][1]["cases"].append(prior["runs"][1]["cases"][0])
        with self.assertRaises(ValueError):
            resume()

    def test_complete_profiles_and_effective_default_effort(self):
        proof = self.proof
        self.assertEqual(self.check_lock(proof), proof["freeze"])
        for backend, effort in (("deepseek", "none"), ("openai", "default")):
            self.args.live = backend
            proof["freeze"].update(backend=backend, effort=effort)
            for p in proof["profiles"]:
                p.update(backend="compatible" if backend == "openai" else backend, effort=effort)
            self.assertEqual(self.check_lock(proof), proof["freeze"])

    def test_profiles_must_exactly_match_the_frozen_candidates(self):
        rows = self.proof["profiles"]
        for profiles in (rows[:-1], rows + [rows[0]], rows[:-1] + [rows[0]]):
            with self.assertRaises(ValueError):
                self.check_lock(dict(self.proof, profiles=profiles))
        for field, value in (("model", "other"), ("kind", "other"), ("base", "other"), ("backend", "other"),
                             ("effort", "high"), ("count", 11), ("trials", 2), ("trials", 3), ("trials", True)):
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                self.check_lock(dict(self.proof, profiles=[dict(rows[0], **{field: value}), *rows[1:]]))
        for field in ("version", "split", "suite"):
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.check_lock(dict(self.proof, **{field: "other"}))
        for field in ("backend", "base", "effort", "protocol", "pluginSha256", "maxRounds"):
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.check_lock(dict(self.proof, freeze=dict(self.proof["freeze"], **{field: "other"})))
        only = deepcopy(self.proof)
        only["freeze"]["catalog"].pop()
        only["profiles"] = rows[:6]
        self.args.models.pop()
        with self.assertRaises(ValueError):
            self.check_lock(only)
