"""Reprice archived token traces with this account's read-only catalog. Never run a model."""
from collections import Counter, defaultdict
from decimal import Decimal
import gzip
import json
import math
from pathlib import Path
import sys

sys.path.insert(0, "scripts")
from release_eval import BANKS, MODELS, inventory, candidates


def tasks():
    return [(name, task) for name, bank in BANKS.items() for task in bank.cases.values()
            if name != "release" or task["split"] == name]


def inputs():
    for _, t in tasks():
        yield dict(prompt=t["prompt"], edit=t.get("mode") == "edit" if "mode" in t else t["group"] not in ("locate", "retrieval"),
                   focused=bool(t.get("current")), extra=len(set(t.get("attachments", ())) - {t.get("current")}),
                   history=t.get("history", []))


def sample_bank():
    primary, stress = defaultdict(list), defaultdict(list)
    for name in ("standard", "engineering", "context"):
        source = Path(f"benchmarks/agent-64-v4/full-recheck/after/{name}-kimi.json")
        run, = json.loads(source.read_text())["runs"]
        assert (run["model"], run["effort"]) == (MODELS[0], "default")
        for c in run["cases"]:
            primary[name, "fixed", c["group"]].append(c["metrics"]["traces"])
    for relative in ("v1/dev.json", "v2/dev.json.gz", "v4/new.json.gz", "v5/new.json.gz"):
        path = Path("benchmarks/routing-" + relative)
        data = json.loads(gzip.decompress(path.read_bytes()) if relative.endswith(".gz") else path.read_bytes())
        for r in data["runs"]:
            if r["model"] not in (MODELS[0], MODELS[2]):
                continue
            if r["model"] == MODELS[0] and r["effort"] not in ("default", "max"):
                continue
            group = "fixed" if r["model"] == MODELS[0] else "auto"
            for c in r["cases"]:
                if relative.startswith(("v4/", "v5/")):
                    stress[group, c["group"]].append(c["metrics"]["traces"])
                elif group == "fixed" and r["effort"] == "default":
                    primary["release", group, c["group"]].append(c["metrics"]["traces"])
                elif group == "auto" and r["effort"] in ("none", "low", "high"):
                    primary["release", r["effort"], c["group"]].append(c["metrics"]["traces"])
    return primary, stress


def quote(traces, rates, initial, maximum, cold=False):
    value = Decimal(0)
    for t in traces:
        u = t["usage"]
        hits = 0 if cold else (u.get("cachedInput") or 0)
        unit = u["input"] - hits
        out = min(u["output"], maximum)
        # One extra half-input for larger excerpts and test diagnostics in the pressure case.
        if cold:
            unit = math.ceil(unit*1.5)
            out = min(math.ceil(out*1.25), maximum if out > initial else initial)
        value += rates["input"]*unit + rates["cachedInput"]*hits + rates["output"]*out
    return value / 1_000_000


def estimate(catalog, routes):
    rates = {r["id"]: {k: Decimal(str(v)) for k, v in r["rates"].items()} for r in catalog["catalog"]}
    primary, stress = sample_bank()
    result = {}
    for version, choices in routes.items():
        assert len(choices) == sum(map(len, inventory().values()))
        for auto in (False, True):
            nominal, high = Decimal(0), Decimal(0)
            arms, limits = Counter(), Counter()
            for (name, t), choice in zip(tasks(), choices):
                copies = 3 if name == "release" else 1
                model = choice["model"] if auto else MODELS[0]
                level = choice["effort"] if auto else "default"
                if choice["upgrades"] or auto and model != MODELS[2]:
                    raise ValueError("本估计仅适用于本轮已核实的实际路径")
                group = t["group"]
                category = {"locate":"retrieval", "rename":"refactor", "combined":"refactor", "test":"fix",
                            "path":"refactor", "context":"fix", "logic":"fix"}.get(group, group)
                cap = choice["autoLimit" if auto else "fixedLimit"]
                ceiling = min(32768, choice["window"] // 2, 2*cap)
                data = primary["release", level, category] if auto else primary[name, "fixed", group]
                if not data:
                    raise ValueError(f"缺少 {name} {level} {category} 样本")
                medium = [quote(rows, rates[model], cap, ceiling) for rows in data]
                upper = [quote(rows, rates[model], cap, ceiling, cold=True) for rows in
                         data + stress["auto" if auto else "fixed", category]]
                nominal += copies * sum(medium)/len(medium)
                high += copies * sorted(upper)[math.ceil(len(upper)*.95)-1]
                arms[f"{model} {level}"] += copies
                limits[cap] += copies
            result[version + ("Auto" if auto else "Fixed")] = dict(typicalUSD=float(nominal), stressUSD=float(high),
                                                                     choices=arms, initialLimits=limits)
    return dict(arms=result, typicalUSD=sum(x["typicalUSD"] for x in result.values()),
                stressUSD=sum(x["stressUSD"] for x in result.values()), catalog=catalog)


if __name__ == "__main__":
    if sys.argv[1:] == ["--visible"]:
        print(json.dumps(list(inputs())))
    else:
        catalog = candidates(Path(sys.argv[1]), Path(sys.argv[2]))
        routes = {key: json.loads(Path(file).read_text()) for key, file in zip(("old", "new"), sys.argv[3:])}
        assert len(routes) == 2
        print(json.dumps(estimate(catalog, routes), indent=2, ensure_ascii=False))
