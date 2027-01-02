"""Freeze or audit 1.1 regression inputs offline. A paid run requires a separate budget and manifest confirmation."""
import argparse
from collections import Counter
from contextlib import ExitStack
from decimal import Decimal
import gzip
from io import BytesIO
import json
import os
from pathlib import Path
import re
import sys
from tempfile import TemporaryDirectory
from xml.etree import ElementTree
from zipfile import ZipFile

import eval as runner
from release_eval import BASE, MODELS, environment, inventory, remaining, routing_suite, save, sha, timestamp, tools
from test_artifact import payload
import routing_calibration
import direct_calibration
import acceptance_report as report


# No lookup by display name or silent account/alias substitution. The first ID is always the manual control.
POOLS = {"deepseek": ["deepseek-v4-pro", "deepseek-flash"], "openai": ["gpt-5.3-codex", "gpt-5.4-mini"],
         "openrouter": MODELS}
FIXED = {s: [POOLS[s][0], level] for s, level in zip(POOLS, ("high", "medium", "default"))}
REPLAY = ["scripted", "mirror"]
ORIGINAL = "9575515cba51cd711e279cb42379678359e5719444f250c526d248b02f2a8814"


def digest(item):
    return sha(json.dumps(item, ensure_ascii=False, allow_nan=False, sort_keys=True).encode())


def artifact(archive):
    jar, fingerprint = payload(archive)
    with ZipFile(BytesIO(jar)) as lib:
        version = ElementTree.fromstring(lib.read("META-INF/plugin.xml")).findtext("version")
        policy = lib.read("routing-v1.json")
        direct = lib.read("routing-direct-v1.json")
    if (version != "1.1.0" or policy != routing_calibration.resource(gzip.decompress(routing_calibration.DEV.read_bytes()))
            or direct != direct_calibration.resource(gzip.decompress(direct_calibration.SOURCE.read_bytes()))):
        raise ValueError("需要 1.1.0 安装包及已审核的开发卷校准数据")
    return dict(version=version, zipSha256=fingerprint, pluginSha256=sha(jar),
                routingPolicy=sha(policy), directPolicy=sha(direct))


def candidates(service, snapshot):
    if (set(snapshot) != {"base", "catalog"} or snapshot["base"] != runner.MATRIX_BASES[service]
            or [m["id"] for m in snapshot["catalog"]] != POOLS[service]):
        raise ValueError("服务地址、模型 ID 或候选顺序不符")
    for n, model in enumerate(snapshot["catalog"]):
        rates = model.get("rates", {})
        if (set(model) - {"id", "context", "outputLimit", "efforts", "parameters", "inputs", "rates", "specialty", "publicCatalog"}
                or set(rates) - {"input", "output", "cachedInput", "cacheWrite", "cacheWrite12h"}
                or any(type(r) not in (int, float) or not 0 <= r < 1000 for r in rates.values())
                or any(type(model[k]) is not int or model[k] <= 0 for k in ("context", "outputLimit") if k in model)
                or any(not isinstance(model[k], list) or not all(isinstance(v, str) for v in model[k])
                       for k in ("efforts", "parameters", "inputs") if k in model)):
            raise ValueError("服务能力快照包含异常字段或费率")
        required = FIXED[service][1].upper() if n == 0 else "LOW"
        if (model.get("publicCatalog") or model.get("specialty") or "tools" not in model.get("parameters", [])
                or "text" not in model.get("inputs", ["text"] if service == "deepseek" else [])
                or service != "openrouter" and required not in model.get("efforts", [])
                or service == "openrouter" and not (model.get("context") and model.get("outputLimit") and model.get("efforts"))
                or any(not rates.get(k) for k in ("input", "output"))):
            raise ValueError("缺少已授权的文本候选、工具能力、指定档位或有效单价")
    return snapshot


def manifest(archive, name, parallel, catalogs=None, budget=None):
    live = catalogs is not None
    if (live != (budget is not None) or live and (set(catalogs) != set(POOLS) or not runner.valid_budget(budget))
            or type(parallel) is not int or parallel not in range(1, 9)):
        raise ValueError("冻结实测须同时提供三个服务目录、正数美元总预算及有效并发数")
    frozen = {s: candidates(s, catalogs[s]) for s in POOLS} if live else None
    record = Path("benchmarks/release-1.0/live/manifest.json").read_bytes()
    tasks = inventory()["release"]
    if (sha(record) != ORIGINAL or tasks != json.loads(record)["tasks"]["release"]
            or Counter(t["language"] for t in tasks) != dict.fromkeys(("kotlin", "python", "java"), 24)):
        raise ValueError("只允许已用过的 72 道 release 回归题，题目、工程或判分依据已变化")
    sources = {p: routing_suite.sources[p] for t in tasks for p in routing_suite.cases[t["id"]]["sources"]}
    state = runner.suite_hash(routing_suite, "routing", comparison=True, paired=True)
    protocol = state.hexdigest()
    for path in sorted(sources):
        state.update(sources[path].encode())
    files = {k: v for k, v in tools().items() if not k.startswith("tests/eval/test_")}
    for script in ("acceptance.py", "acceptance_report.py", "paired_report.py", "routing_report.py",
                   "routing_calibration.py", "direct_calibration.py"):
        path = Path("scripts", script)
        files[str(path)] = sha(path.read_bytes())
    blocks = [dict(backend=backend, trial=trial) for backend in POOLS for trial in (1, 2, 3)]
    logical = len(tasks) * len(blocks) * 2
    return dict(campaign=name, mode="live" if live else "offline", artifact=artifact(archive), budgetUSD=budget,
                environment=environment(), parallel=parallel, split="release", purpose="regression", tasks=tasks,
                protocol=protocol, suiteVersion=state.hexdigest(),
                historicalManifest=ORIGINAL, historicalReuse=0, workspaceSha256=digest([routing_suite.dependencies, sources]),
                scorerSha256=digest({k: v for k, v in files.items() if k.endswith(("_checks.py", "/eval.py"))}),
                tools=files, candidates=frozen, fixed=FIXED, pools=POOLS, replay=None if live else REPLAY,
                configurationsSha256=digest([FIXED, POOLS, frozen]), blocks=blocks, logicalAttempts=logical,
                maxRounds=6, maxRequests=logical * 6, maxAdditionalBranchRequests=logical // 2 * 4,
                maxUniqueRequests=logical * 8,
                comparison=dict(quality=["passed", "majority", "stable"], strata=["overall", "high"],
                                minSavings=0.10, maxP95Ratio=1.20, pairedProjectResamples=10000))


def verify(root, archive):
    path = root / "manifest.json"
    raw = path.read_bytes()
    lock = json.loads(raw)
    expected = manifest(archive, root.name, lock["parallel"], lock["candidates"], lock["budgetUSD"])
    if digest(lock) != digest(expected):
        raise ValueError("安装包、任务、判分器、配置或环境与冻结清单不符")
    return lock, sha(raw)


def options(root, lock, block, allowance):
    flags = ["--compare-auto", "--suite", "routing", "--split", "release", "--compare-trial", str(block["trial"]),
             "--parallel", str(lock["parallel"]), "--budget", format(allowance, "f")]
    if lock["mode"] == "live":
        service = block["backend"]
        catalog = root / f"{service}.json"
        if json.loads(catalog.read_bytes()) != lock["candidates"][service] | dict(ide=lock["environment"]["ide"]):
            raise ValueError("冻结目录已改变")
        flags += ["--live", service, "--model", ",".join(POOLS[service]), "--effort", FIXED[service][1],
                  "--catalog-lock", str(catalog)]
    else:
        for model in REPLAY:
            flags += ["--replay", model]
    return runner.arguments(flags, acceptance=True)


def preflight(lock, root, keys):
    # Check all three authenticated catalogs before starting the first paid task.
    for service in POOLS:
        env = dict(os.environ, CODETWILL_EVAL_KEY=keys[service])
        available = runner.catalog(env, [f"-Deval.backend={service}"])
        by_id = {m["id"]: m for m in available}
        expected = lock["candidates"][service]
        if (any(m not in by_id or by_id[m]["base"] != expected["base"] for m in POOLS[service])
                or [by_id[m]["features"] for m in POOLS[service]] != expected["catalog"]):
            raise ValueError("授权目录、能力或价格与冻结清单不符，未启动推理")
        save(root / f"{service}.json", expected | dict(ide=lock["environment"]["ide"]))


def execute(root, archive, confirmed, budget):
    lock, fingerprint = verify(root, archive)
    live = lock["mode"] == "live"
    if confirmed != (fingerprint if live else None) or budget != lock["budgetUSD"]:
        raise ValueError("实测须单独确认冻结清单 SHA-256 与相同总预算，离线清单不可转为实测")
    if set(root.iterdir()) != {root / "manifest.json"}:
        raise ValueError("该批次已经启动或含有旧记录，禁止补考")
    if (os.environ.get("CODETWILL_TEST_SHA") != lock["artifact"]["zipSha256"]
            or sha(Path(os.environ["CODETWILL_TEST_JAR"]).read_bytes()) != lock["artifact"]["pluginSha256"]):
        raise ValueError("请通过 scripts/eval.sh --acceptance 载入同一份 SDK 安装包")
    keys = {}
    if live:
        keys = {s: os.environ.pop(f"CODETWILL_ACCEPTANCE_{s.upper()}_KEY", "").strip() for s in POOLS}
        if not all(keys.values()):
            raise ValueError("需要三个服务各自的专用评测凭据")
    save(root / "started.json", dict(at=timestamp(), manifest=fingerprint))
    spent = Decimal(0)
    completed = 0
    try:
        if live:
            preflight(lock, root, keys)
        for n, block in enumerate(lock["blocks"]):
            if verify(root, archive)[1] != fingerprint:
                raise ValueError("冻结清单已更改")
            allowance = remaining(Decimal(budget or "100"), spent)
            args = options(root, lock, block, allowance)
            print(f'{n+1}/{len(lock["blocks"])}', lock["mode"], block, flush=True)
            with ExitStack() as stack:
                sandbox = stack.enter_context(TemporaryDirectory(dir=BASE.resolve()))
                data = runner.run(args, Path(sandbox), stack, credential=keys.get(block["backend"]))
            path = root / f"{n:02}.json"
            save(path, dict(data, manifest=fingerprint))
            settled = report.validate(lock, fingerprint, n, path, allowance)
            spent += settled["knownSpend"]
            save(root / f"{n:02}.receipt.json", dict(at=timestamp(), digest=sha(path.read_bytes()), cumulativeUSD=str(spent)))
            completed += 1
    finally:
        save(root / "stopped.json", dict(at=timestamp(), completed=completed, settledBlocksUSD=str(spent),
                                         totalUSD=str(spent) if completed == len(lock["blocks"]) else None))
    return report.audit(root, lock, fingerprint)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["prepare", "verify", "run", "audit"])
    parser.add_argument("name")
    parser.add_argument("--zip", required=True, type=Path)
    parser.add_argument("--parallel", type=int, choices=range(1, 9))
    parser.add_argument("--catalog", nargs=3, metavar=("DEEPSEEK", "OPENAI", "OPENROUTER"), type=Path)
    parser.add_argument("--budget", help="只用于冻结目录时设置本批的美元总预算")
    parser.add_argument("--confirm-budget", help="单独确认已冻结的总预算")
    parser.add_argument("--live", metavar="MANIFEST_SHA256")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_-]{0,60}", args.name):
        parser.error("无效批次名")
    if args.action != "prepare" and any(x is not None for x in (args.parallel, args.catalog, args.budget)):
        parser.error("并发、模型目录与总预算在 prepare 时冻结")
    if args.action != "run" and (args.live is not None or args.confirm_budget is not None):
        parser.error("只有 run 接受单独的预算和实测确认")
    root = BASE / args.name
    if args.action == "prepare":
        catalogs = {s: json.loads(p.read_bytes()) for s, p in zip(POOLS, args.catalog)} if args.catalog else None
        lock = manifest(args.zip, args.name, args.parallel or 4, catalogs, args.budget)
        root.mkdir(parents=True)
        save(root / "manifest.json", lock)
    if args.action == "run":
        execute(root, args.zip, args.live, args.confirm_budget)
    else:
        lock, fingerprint = verify(root, args.zip)
        print(root / "manifest.json", fingerprint, lock["mode"], lock["logicalAttempts"], "logical attempts")
        if args.action == "audit":
            report.audit(root, lock, fingerprint)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, TypeError, OSError) as exc:
        sys.exit(str(exc))
