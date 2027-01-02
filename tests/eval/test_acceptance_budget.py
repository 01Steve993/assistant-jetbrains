"""Cost projection reads only prior receipts. No grades or historical rows may enter acceptance."""
from decimal import Decimal
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
import acceptance_budget as budget
from release_eval import inventory


class HistoricalCosts(unittest.TestCase):
    def test_missing_auto_summary_is_unknown_and_never_free(self):
        result = budget.estimate(inventory()["release"], None)
        self.assertIsNone(result["mainUSD"])
        self.assertIsNone(result["families"]["openai"]["autoUSD"])
        self.assertEqual(result["families"]["openrouter"]["autoUSD"], Decimal("0.10413996620"))
        self.assertEqual(result["families"]["openrouter"]["fixedUSD"], Decimal("0.402300024"))
        self.assertIsNone(result["branchUSD"])
        self.assertEqual(result["reusedAttempts"], 0)

    def test_forecast_requires_same_questions_and_intact_source(self):
        with self.assertRaises(ValueError):
            budget.estimate(inventory()["release"][:-1], None)
        with tempfile.TemporaryDirectory() as root:
            data = Path(root) / "unknown.csv"
            data.write_text("API,配置,作答数,美元\nopenai,智能路由,1,0\n")
            with self.assertRaises(ValueError):
                budget.estimate(inventory()["release"], data)
