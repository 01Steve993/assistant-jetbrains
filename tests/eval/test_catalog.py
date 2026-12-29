"""Exercise the batch entry point without starting an IDE or using a real key."""
import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import eval as runner


class AccountCatalog(unittest.TestCase):
    def run_cli(self, *options):
        with patch.object(sys, "argv", ["eval.py", "--live", "openrouter", *options]):
            return runner.run(runner.arguments(), None, None)

    @patch.dict(os.environ, {"CODETWILL_EVAL_KEY": ""})
    @patch.object(sys.stdin, "isatty", return_value=False)
    def test_listing_requires_key(self, _):
        with patch.object(runner, "catalog") as get, self.assertRaisesRegex(SystemExit, "缺少"):
            self.run_cli("--list-models")
        get.assert_not_called()

    @patch.dict(os.environ, {"CODETWILL_EVAL_KEY": "synthetic"})
    def test_explicit_batch_rejects_missing_model_before_inference(self):
        with patch.object(runner, "catalog", return_value=[{"id": "account/one"}]) as get:
            with self.assertRaisesRegex(SystemExit, "old/blocked"):
                self.run_cli("--model", "account/one,old/blocked", "--budget", "1")
        self.assertEqual(get.call_args.args[0]["CODETWILL_EVAL_KEY"], "synthetic")

    @patch.dict(os.environ, {"CODETWILL_EVAL_KEY": "synthetic"})
    def test_catalog_error_is_not_replaced_by_a_public_list(self):
        with patch.object(runner, "catalog", side_effect=SystemExit("认证失败")) as get:
            with self.assertRaisesRegex(SystemExit, "认证失败"):
                self.run_cli("--model", "account/one", "--budget", "1")
        get.assert_called_once()


if __name__ == "__main__":
    unittest.main()
