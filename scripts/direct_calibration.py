"""Reproduce the separate direct-provider development profiles without raw prompts or accounts."""
from decimal import Decimal
from hashlib import sha256
import json
from pathlib import Path
import sys

import routing_report

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "benchmarks/routing-v2/direct-dev.json.gz"
BUNDLE = ROOT / "src/main/resources/routing-direct-v1.json"
SOURCE_SHA = "17ebe5905eaca75786165825a040211bebd93cbdefc15aa575b355fc05007616"
RAW_SHA = {
    "openai": "07d02b677ed36025620fe8da852fee09f4a865a012b586fb2414e8db2eba0a7b",
    "deepseek": "3f3a43103428121053fb43b69a7658e70626c1879a9731732ec05e0a65d6fb56",
}
MATRICES = {
    "openai": {"gpt-5.4-mini": ["low"], "gpt-5.3-codex": ["medium"]},
    "deepseek": {"deepseek-flash": ["low"], "deepseek-v4-pro": ["high"]},
}
COHORT = dict(
    mode="live", suite="routing", split="dev", repeat=3, maxRounds=6, currency="USD", evidenceVersion="bundled",
    protocol="cc9330f3df1d0f4cce0b193abb68892bf335f3f80c204ff5168578bd4acb7e88",
    suiteVersion="78fc899528b8a9127ff4422f9a1b116917d6c432d733341615fe08d640b8e4c1",
    pluginSha256="0f6ee8bf271993b89a0db803654ecb29e1083aecd1b892e103d7d6762c93a72a",
    zipSha256="4d07fb40e553ceaa004b9faa1beb20394c60cfda4844b8e4101e618ee921da86",
)


def _anonymous(key):
    return sha256(key.encode()).hexdigest()[:12]


def compact(directory):
    """Optional private reproduction from exactly two reviewed fixed files. Never scan the directory."""
    reports = {}
    for provider, digest in RAW_SHA.items():
        data = (directory / "raw" / f"{provider}-fixed.json").read_bytes()
        if sha256(data).hexdigest() != digest:
            raise ValueError("Unreviewed direct report")
        raw = json.loads(data, parse_float=Decimal)
        routing_report.evidence(raw)  # Validate original IDs, families and trial metadata before removing identifiers.
        keep = (*COHORT, "ide", "backend", "base", "matrix", "catalog", "knownSpend", "pricingVersion")
        report = {k: raw[k] for k in keep}
        report.update(rawSha256=digest, planned=[_anonymous(k) for k in raw["planned"]], runs=[])
        for run in raw["runs"]:
            cases = []
            for c in run["cases"]:
                if c.get("proof") or c["passed"] != ("reason" not in c):
                    raise ValueError("Reused or unfinished case")
                m = c["metrics"]
                metrics = {k: m[k] for k in ("outcome", "effort", "routed", "rounds", "durationMs", "cost")}
                metrics["traces"] = [
                    {k: t[k] for k in ("usage", "charge", "model", "effort", "finished", "issue", "upgrade") if k in t}
                    for t in m["traces"]
                ]
                cases.append(dict(id=_anonymous(c["id"]), metrics=metrics,
                                  **{k: c[k] for k in ("trial", "group", "language", "risk", "passed")}))
            report["runs"].append(dict(cases=cases, **{k: run[k] for k in ("model", "strategy", "effort")}))
        reports[provider] = report
    return json.dumps(reports, sort_keys=True, separators=(",", ":"), default=str).encode()


def _check_cost(run, rates):
    total = Decimal(0)
    for case in run["cases"]:
        m = case["metrics"]
        if (type(case["passed"]) is not bool or m["routed"] is not False
                or m["effort"].lower() != run["effort"] or m.get("cost") is None):
            raise ValueError("Unverified result")
        amount = Decimal(0)
        for t in m["traces"]:
            u, charge = t.get("usage"), t.get("charge")
            if (t["finished"] is not True or not u or set(u) != {"input", "output", "cachedInput"}
                    or any(type(v) is not int or v < 0 for v in u.values()) or u["cachedInput"] > u["input"]
                    or not charge or charge["currency"] != "USD" or charge["source"] != "reference"):
                raise ValueError("Invalid direct usage")
            expected = ((u["input"] - u["cachedInput"]) * rates["input"] + u["cachedInput"] * rates["cachedInput"]
                        + u["output"] * rates["output"]) / 1_000_000
            if charge.get("amount") is None or expected != Decimal(charge["amount"]):
                raise ValueError("Direct receipt disagrees with frozen prices")
            amount += expected
        if amount != Decimal(m["cost"]):
            raise ValueError("Incomplete case cost")
        m["cost"] = amount
        total += amount
    return total


def profiles(reports):
    sys.path.insert(0, str(ROOT / "tests/eval"))
    from routing_suite import cases
    dev = {_anonymous(k): c for k, c in cases.items() if c["split"] == "dev"}
    if len(dev) != 72 or reports.keys() != RAW_SHA.keys():
        raise ValueError("Incomplete direct cohort")
    rows = []
    for provider, report in reports.items():
        if (report["backend"] != provider or report["rawSha256"] != RAW_SHA[provider]
                or report["matrix"] != MATRICES[provider] or report.get("stopReason")
                or any(report.get(k) != v for k, v in COHORT.items()) or set(report["planned"]) != dev.keys()):
            raise ValueError("Unexpected direct development matrix")
        rates = {m["id"]: {k: Decimal(v) for k, v in m["rates"].items()} for m in report["catalog"]}
        spend = Decimal(0)
        for run in report["runs"]:
            if run["strategy"] != "fixed" or [run["effort"]] != MATRICES[provider].get(run["model"]):
                raise ValueError("Unexpected direct model or effort")
            spend += _check_cost(run, rates[run["model"]])
            for case in run["cases"]:
                task = dev.get(case["id"])
                if not task:
                    raise ValueError("Unexpected task outside development split")
                case.update(id=task["id"], family=task["family"])
        if spend != Decimal(report["knownSpend"]):
            raise ValueError("Incomplete direct ledger")
        report["planned"] = [dev[k]["id"] for k in report["planned"]]
        # Reuse the same official base, catalog, route, label, trial and interruption checks as OpenRouter.
        rows.extend(routing_report.evidence(report)["profiles"])
    if len(rows) != 24:
        raise ValueError("Expected four models and six complete task groups")
    return rows


def resource(data):
    if sha256(data).hexdigest() != SOURCE_SHA:
        raise ValueError("Unreviewed anonymized direct matrix")
    rows = profiles(json.loads(data))
    header = dict(version=1, split="dev", suite=COHORT["suiteVersion"])
    entries = [json.dumps(row, separators=(",", ":"), sort_keys=True) for row in rows]
    return (json.dumps(header)[:-1] + ', "profiles": [\n' + ",\n".join(entries) + "\n]}\n").encode()
