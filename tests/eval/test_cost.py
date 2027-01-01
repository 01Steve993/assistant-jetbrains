"""Cost gates compare complete batches and include failures in the denominator's spend."""
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest


def batch(cost, hits=30, model="model"):
    def case(key, passed, price, size, cached):
        usage = {"input": size, "output": 2, "cachedInput": cached}
        metrics = dict(rounds=1, outcome="completed", durationMs=10, toolCalls=0, cost=price,
                       inputTokens=size, outputTokens=2, traces=[dict(usage=usage, tools=[])])
        return dict(id=key, passed=passed, reason="wrong_patch", metrics=metrics)

    cases = [case("a", True, 1, 90, hits), case("b", False, cost, 10, 10)]
    return dict(mode="offline", suiteVersion="test", maxRounds=6, pluginSha256="local", backend="scripted",
                planned=["a", "b"], runs=[dict(model=model, effort="default", cases=cases)])


class CostComparison(unittest.TestCase):
    def compare(self, new, expected):
        script = Path(__file__).resolve().parents[2] / "scripts/compare-evals.py"
        with TemporaryDirectory() as tmp:
            a, b = Path(tmp) / "a.json", Path(tmp) / "b.json"
            a.write_text(json.dumps(batch(1)))
            b.write_text(json.dumps(new))
            result = subprocess.run([sys.executable, "-B", script, "--fail-on-cost-regression", a, b,
                                     "--markdown", Path(tmp) / "result.md"], text=True, capture_output=True)
            self.assertEqual(result.returncode, expected, result.stderr)
            if expected != 2:
                return (Path(tmp) / "result.md").read_text()

    def test_weighted_cache_and_failed_task_cost(self):
        self.assertIn("输入命中率 40.00%", self.compare(batch(1), 0))
        self.assertIn("+50.00%", self.compare(batch(2), 1))
        self.assertIn("-50.00%", self.compare(batch(0), 0))

    def test_missing_and_invalid_data(self):
        self.assertIn("整体命中率未知", self.compare(batch(None, None), 3))
        self.compare(batch(1, 91), 2)
        self.compare(batch(1, model="different"), 2)

    def test_style_and_behavior_results(self):
        data = batch(1)
        a, b = data["runs"][0]["cases"]
        a.update(group="style", checks={"behavior": True, "missed": []})
        b.update(group="style", reason="style_mismatch", checks={"behavior": True, "missed": ["f_string"]})
        report = self.compare(data, 0)
        self.assertIn("功能通过 2 题，同时符合风格 1 题", report)
        self.assertIn("未满足 f_string", report)
        b["checks"]["missed"] = []
        self.compare(data, 2)


if __name__ == "__main__":
    unittest.main()
