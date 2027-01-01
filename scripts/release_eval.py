"""Prepare, run or audit a single cross-version comparison. No inference during preparation."""
import argparse
import hashlib
import json
import os
import platform
from datetime import datetime, timezone
from decimal import Decimal, ROUND_FLOOR
from io import BytesIO
from pathlib import Path
import re
import subprocess
import sys
from urllib.request import Request, HTTPRedirectHandler, build_opener
from zipfile import ZipFile

from test_artifact import payload

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tests/eval"))
import suite
import engineering
import context_suite
import routing_suite


BASE = Path("build/eval")
BASELINE = "cf59a9549995da82f2cbc28a623ccc682bbbc86cef70927f20a8ed442dd55504"
MODELS = ["moonshotai/kimi-k3.2-flash", "z-ai/glm-5.4", "deepseek/deepseek-v4.1-flash-1214"]
PRODUCT = "https://openrouter.ai/api/v1"
BANKS = {"standard": suite, "engineering": engineering, "context": context_suite, "release": routing_suite}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def timestamp():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def save(path, content):
    with path.open("x", encoding="utf-8") as out:
        json.dump(content, out, sort_keys=True, ensure_ascii=False, indent=2, allow_nan=False)
        out.write("\n")


def schedule():
    result = []
    for i, (name, size) in enumerate([("standard", 36), ("engineering", 12), ("context", 16)] + [("release", 72)] * 3):
        for build in (("new", "old") if i % 2 else ("old", "new")):
            result.append(dict(build=build, suite="routing" if name == "release" else name,
                               split="release" if name == "release" else None, trial=max(1, i - 2), tasks=size))
    return result


def inventory():
    """Expose hash commitments, per-task strata and attribution, never answer keys."""
    names = {}
    for name, bank in BANKS.items():
        items = []
        for key, task in bank.cases.items():
            if name == "release" and task["split"] != "release":
                continue
            oracle = bank.oracles[key] if name == "release" else {}
            source = {p: bank.sources.get(p) for p in task.get("sources", [])}
            full = json.dumps([task, oracle, source], sort_keys=True, ensure_ascii=False)
            items.append({field: task[field] for field in ("id", "group", "risk", "language", "origin", "rootCause")
                          if field in task} | dict(digest=sha(full.encode())))
        names[name] = items
    if [len(v) for v in names.values()] != [36, 12, 16, 72]:
        raise ValueError("题集规模变化")
    return names


def remaining(limit, spent):
    amount = (limit - spent).quantize(Decimal("0.00000001"), rounding=ROUND_FLOOR)
    if amount <= 0 or spent < 0:
        raise ValueError("没有可预留的剩余预算")
    return amount


def tools():
    paths = [Path("scripts", x) for x in ("eval.py", "eval.sh", "release_eval.py", "release_report.py",
             "sdk.sh", "test_artifact.py", "compare-evals.py", "smoke.py")]
    paths.extend(p for p in Path("tests/eval").rglob("*") if p.suffix in (".py", ".kt", ".xml", ".java"))
    return {str(path): sha(path.read_bytes()) for path in sorted(paths)}


def environment():
    ide = Path(os.environ.get("PYCHARM_HOME", Path.home() / "Applications/PyCharm.app/Contents"))
    product = (ide / "Resources/product-info.json").read_bytes()
    info = json.loads(product)
    if info["productCode"] != "PY" or not Path("/usr/bin/sandbox-exec").is_file():
        raise ValueError("需要本机隔离的 PyCharm 和 macOS 判分沙箱")
    return dict(ide="PY-" + info["buildNumber"], product=sha(product), python=platform.python_version(),
                os=platform.system(), machine=platform.machine(), osVersion=platform.release(),
                runtime=sha((ide / "jbr/Contents/Home/release").read_bytes()))


def builds(old, new):
    result = {}
    for label, archive in (("old", old), ("new", new)):
        jar, digest = payload(archive)
        with ZipFile(BytesIO(jar)) as lib:
            policy, = [p for p in lib.namelist() if p.endswith("routing-v1.json")]
            evidence = lib.read(policy)
            descriptor = lib.read("META-INF/plugin.xml").decode()
        version = re.search(r"<version>([^<]+)</version>", descriptor).group(1)
        result[label] = dict(zipSha256=digest, pluginSha256=sha(jar), version=version,
                             routingPolicy=sha(evidence), calibrated=bool(json.loads(evidence)["profiles"]))
    if (result["old"]["zipSha256"] != BASELINE or result["new"]["version"] != "1.0.0"
            or result["new"]["pluginSha256"] == result["old"]["pluginSha256"]):
        raise ValueError("需要指定已归档的 0.6.0 与不同的 1.0.0 安装包")
    return result


def candidates(old, new):
    data = json.loads(old.read_bytes())
    if data != json.loads(new.read_bytes()) or data["base"] != PRODUCT or [m["id"] for m in data["catalog"]] != MODELS:
        raise ValueError("两版需相同的 OpenRouter 目录和指定候选，禁止变更候选或顺序")
    for m in data["catalog"]:
        if ("text" not in m["inputs"] or not m["efforts"] or not m["context"] or not m["outputLimit"]
                or any(not 0 < Decimal(str(m["rates"][k])) < 1000 for k in ("input", "output"))):
            raise ValueError("候选能力或费率缺失")
    return data


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def account():
    key = os.environ.get("CODETWILL_EVAL_KEY", "").strip()
    if not key:
        raise ValueError("未提供评测专用的 OpenRouter 凭据")
    request = Request(PRODUCT + "/key", headers={"Authorization": "Bearer " + key})
    with build_opener(NoRedirect).open(request, timeout=20) as page:
        usage = json.loads(page.read(65536), parse_float=Decimal)["data"]["usage"]
    if type(usage) not in (int, Decimal) or usage < 0:
        raise ValueError("读取不到当前凭据累计用量")
    return str(usage)


def prepare(root, args):
    live = args.catalog is not None
    if live and args.budget is None:
        raise ValueError("真实对照必须指定本批确认的预算")
    budget = args.budget or "10"
    if not re.fullmatch(r"[0-9]{1,7}(?:\.[0-9]{1,8})?", budget) or Decimal(budget) <= 0:
        raise ValueError("无效的美元预算")
    lock = dict(mode="live" if live else "offline", preparedAt=timestamp(), campaign=root.name, budgetUSD=budget,
                artifacts=builds(args.old, args.new), environment=environment(), tools=tools(), tasks=inventory(),
                blocks=schedule(), parallel=args.parallel, maxRequests=6720, maxRounds=6,
                candidates=candidates(*args.catalog) if live else dict(base="loopback", replay=["scripted", "mirror", "alternative"]))
    root.mkdir(parents=True)
    path = root / "manifest.json"
    save(path, lock)
    print(path, sha(path.read_bytes()), lock["mode"], "1120 tasks", flush=True)


def report_path(root, n):
    return BASE / f"{root.name}-{n:02}.json"


def verify(root, lock, args):
    if (lock["campaign"] != root.name or lock["blocks"] != schedule() or lock["tasks"] != inventory()
            or lock["tools"] != tools() or lock["artifacts"] != builds(args.old, args.new)
            or lock["environment"] != environment()):
        raise ValueError("运行清单、题库、判分器、安装包或环境已改变，停止评测")


def execute(root, lock, args):
    import release_report as report
    live = lock["mode"] == "live"
    if live != bool(args.live) or (live and sha((root / "manifest.json").read_bytes()) != args.live):
        raise ValueError("实测需显式指定已核对的原始清单指纹")
    verify(root, lock, args)
    if any(report_path(root, n).with_suffix(ext).exists() for n in range(12) for ext in (".json", ".md")):
        raise ValueError("已有同名块，无法覆盖")
    start = account() if live else None
    save(root / "started.json", dict(at=timestamp(), accountUsage=start))
    if live:
        save(root / "catalog-lock.json", lock["candidates"] | dict(ide=lock["environment"]["ide"]))
    spent = Decimal(0)
    count = 0
    try:
        for n, block in enumerate(lock["blocks"]):
            verify(root, lock, args)
            allowance = remaining(Decimal(lock["budgetUSD"]), spent)
            dest = report_path(root, n)
            command = ["bash", "scripts/eval.sh", "--compare-auto", "--compare-trial", str(block["trial"]),
                       "--suite", block["suite"], "--parallel", str(lock["parallel"]), "--output", str(dest),
                       "--budget", format(allowance, "f")]
            if block["split"]:
                command += ["--split", block["split"]]
            env = dict(os.environ, CODETWILL_TEST_ZIP=str(getattr(args, block["build"])))
            if live:
                if json.loads((root / "catalog-lock.json").read_bytes()) != lock["candidates"] | dict(ide=lock["environment"]["ide"]):
                    raise ValueError("候选清单已改变")
                command += ["--live", "openrouter", "--model", ",".join(MODELS), "--catalog-lock", str(root / "catalog-lock.json")]
            else:
                env.pop("CODETWILL_EVAL_KEY", None)
                for model in lock["candidates"]["replay"]:
                    command += ["--replay", model]
            print(n + 1, "/ 12", block["build"], block["split"] or block["suite"], block["trial"],
                  "remaining USD", allowance, flush=True)
            log = root / f"{n:02}.log"
            with log.open("x") as output:
                run = subprocess.run(command, env=env, stdout=output, stderr=subprocess.STDOUT)
            if run.returncode not in (0, 1) or not dest.is_file():
                raise ValueError("未完成区块，已停止。请核对 " + str(log))
            report_data = report.validate_block(lock, n, dest, allowance)
            spent += report_data["knownSpend"]
            count += 1
            save(root / f"{n:02}.receipt.json", dict(at=timestamp(), digest=sha(dest.read_bytes()), cumulativeUSD=str(spent)))
            if n % 2:
                report.validate_pair(report_path(root, n - 1), dest)
            print("completed", count, "settled USD", spent, flush=True)
    finally:
        save(root / "stopped.json", dict(at=timestamp(), completed=count, settledBlocksUSD=str(spent)))
        if live:
            save(root / "account-end.json", dict(at=timestamp(), accountUsage=account()))
    report.publish(root, lock)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["prepare", "run", "audit"])
    parser.add_argument("name", type=str)
    parser.add_argument("--old", type=Path, default=Path("build/v1/dist/rollback-0.6.0-6e53423.zip"))
    parser.add_argument("--new", type=Path, default=Path("build/v1/dist/codetwill-1.0.0.zip"))
    parser.add_argument("--parallel", type=int, choices=range(1, 9), default=4)
    parser.add_argument("--budget")
    parser.add_argument("--catalog", type=Path, nargs=2, help="两次只读目录快照。省略时创建离线清单")
    parser.add_argument("--live", metavar="MANIFEST_SHA256", help="只有 run 和已核对的真实清单可用")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_-]{0,60}", args.name):
        parser.error("无效批次名")
    root = BASE / args.name
    if args.action == "prepare":
        prepare(root, args)
        return
    lock = json.loads((root / "manifest.json").read_bytes())
    if args.action == "run":
        execute(root, lock, args)
    else:
        import release_report
        release_report.publish(root, lock)


if __name__ == "__main__":
    try:
        main()
    except (KeyError, ValueError, OSError) as exc:
        sys.exit(str(exc))
