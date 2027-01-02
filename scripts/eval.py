"""Run CodeTwill tasks in a private PyCharm profile with synthetic source files only."""
import argparse
import getpass
import itertools
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
from contextlib import ExitStack
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from smoke import ide_command, modules

sys.path.insert(0, str(Path("tests/eval").resolve()))
import suite as standard

MATRIX_BASES = {"openrouter": "https://openrouter.ai/api/v1",
                "openai": "https://api.openai.com/v1", "deepseek": "https://api.deepseek.com"}


def routing_reply(prompt, task, faulty):
    from routing_checks import replay
    # Exercise real IDE tools, file IDs and proposal validation. These are fixtures, never model scores.
    proposal = replay(task, faulty)
    if isinstance(proposal, str):
        if task["group"] == "retrieval" and "Tool find_references" not in prompt:
            calls = [{"tool": op, "query": task["symbol"]} for op in ("find_symbol", "find_references")]
            return {"tools": calls + [{"tool": "find_references", "query": alias} for alias in task.get("aliases", [])]}
        if task["group"] == "retrieval" and "Correction:" in prompt and "Tool read_file" not in prompt:
            return {"tools": [{"tool": "read_file", "query": path} for path in task["sources"]]}
        return proposal
    ids = {path: name for name, path in re.findall(r"(?m)^(F\d+) ([^\n]+?) L\d+", prompt)}
    missing = dict.fromkeys(e["path"] for e in proposal if e["op"] != "create" and e["path"] not in ids)
    if missing:
        return {"tools": [{"tool": "read_file", "query": path} for path in list(missing)[:5]]}
    for part in proposal:
        if part["op"] != "create":
            part["id"] = ids[part.pop("path")]
            if "destination" in part:
                part["path"] = part.pop("destination")
    return {"edits": proposal}


def scripted(prompt, faulty, suite):
    task = next(t for t in suite.cases.values()
                if (prompt + "\n").startswith("用户要求\n" + t["prompt"] + "\n"))
    if "split" in task:
        return routing_reply(prompt, task, faulty)
    if "Tool find_symbol" not in prompt:
        calls = [{"tool": op, "query": task["symbol"]} for op in ("find_symbol", "find_references")]
        calls.extend({"tool": "find_references", "query": alias} for alias in task.get("aliases", []))
        return {"title": "工程检索", "tools": calls}
    if task["group"] in ("locate", "retrieval"):
        # Lexical rows can be annotated even when the IDE cannot resolve a symbol.
        # Keep excluding imports, non-calls and method references, including nested labels.
        refs = list(dict.fromkeys(re.findall(r"(?m)^(?:\[text candidate\] )?([\w./-]+:\d+) ", prompt)))
        if not refs:
            return "未找到声明或调用位置。"
        if faulty:
            refs[0] = refs[0].split(":")[0] + ":999"
        return " 和 ".join(chr(96) + ref + chr(96) for ref in refs)
    if "Tool read_file" not in prompt:
        return {"tools": [{"tool": "read_file", "query": path} for path in task["sources"]]}
    edits = []
    for path in dict.fromkeys(x["path"] for x in task["edits"]):
        group = [x for x in task["edits"] if x["path"] == path]
        op = group[0]["op"]
        if op == "create":
            edits.append(dict(op=op, path=path, after="pass\n" if faulty else group[0]["after"]))
            continue
        file_id = re.search(r"(?m)^(F\d+) " + re.escape(path) + r" L\d+", prompt)[1]
        if op == "modify":
            before = suite.sources[path].rstrip("\n")
            after = before
            for x in group:
                after = after.replace(x["before"], x["after"])
            if faulty and task["group"] == "style":
                after = before.replace("raise NotImplementedError", "pass").replace(
                    "UnsupportedOperationException()", "AssertionError()").replace("TODO()", 'error("unfinished")')
            elif faulty and len(task["sources"]) == 1:
                after = "# incorrect\n" + after
            edits.append(dict(op=op, id=file_id, before=before, after=after))
        else:
            edits.append(dict(op=op, id=file_id, path=group[0]["destination"]))
    if faulty and len(edits) > 1:
        edits.pop()
    return {"edits": edits}


class Replay(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path != "/v1/chat/completions" or "Authorization" in self.headers:
            return self.send_error(400)
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        reply = scripted(body["messages"][-1]["content"], body["model"] == "faulty", self.server.suite)
        text = reply if isinstance(reply, str) else json.dumps(reply)
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        dropped = body["model"] == "dropped"
        if self.server.drop_first:
            dropped = next(self.server.requests) == 0
            time.sleep(0.15 if dropped else 0.7)
        frames = [{"choices": [{"delta": {"content": text[:4] if dropped else text},
                                "finish_reason": None if dropped else "stop"}]}]
        if body["model"] != "unmetered":
            frames.append({"choices": [], "usage": {"prompt_tokens": 500, "completion_tokens": 60,
                                                    "prompt_tokens_details": {"cached_tokens": 100}}})
        for frame in frames:
            self.wfile.write(("data: " + json.dumps(frame) + "\n\n").encode())
        if not dropped:
            self.wfile.write(b"data: [DONE]\n\n")

    def log_message(self, *args):
        pass


def valid_id(name):
    return re.fullmatch(r"~?[a-zA-Z0-9][a-zA-Z0-9_/.:+-]{0,150}", name) and not name.startswith("sk-")


def arguments(argv=None, *, acceptance=False):
    parser = argparse.ArgumentParser(description="默认离线回放。--live 使用指定服务，可能产生费用。")
    parser.add_argument("--live", choices=["deepseek", "openai", "ollama", "bailian", "openrouter"])
    parser.add_argument("--model", action="append", help="同平台模型 ID，可重复传入或逗号分隔。省略后交互选择")
    parser.add_argument("--list-models", action="store_true", help="只获取目录，不提交推理请求")
    parser.add_argument("--verify-models", action="store_true", help="单独验证最多 6 个 OpenRouter 模型，每个发送一次短测试，可能计费")
    parser.add_argument("--workspace", help="百炼北京的业务空间 ID，可省略")
    parser.add_argument("--replay", choices=["scripted", "mirror", "alternative", "faulty", "unmetered", "dropped", "dropped-first"], action="append",
                        help="离线回放正确、故意错误或缺失用量的响应。可重复传入")
    parser.add_argument("--effort", choices="default none minimal low medium high xhigh max".split())
    parser.add_argument("--effort-map", type=Path, help="OpenAI、DeepSeek 或 OpenRouter 开发卷，每个模型对应一组档位")
    parser.add_argument("--resume", type=Path, help="沿用相同配置的已计费记录，预算含已完成部分")
    parser.add_argument("--parallel", type=int, choices=range(1, 17), default=1, help="路由评测同时在途的任务数，默认 1")
    parser.add_argument("--max-rounds", type=int, choices=range(1, 7), default=6)
    parser.add_argument("--repeat", type=int, default=1, help="每题每个模型执行次数")
    parser.add_argument("--suite", choices=["standard", "engineering", "context", "routing"], default="standard",
                        help="默认 36 题，engineering 为 12 道 Java 工程题，context 为 16 道同包风格和复杂检索题")
    parser.add_argument("--split", choices=["pilot", "dev", "holdout", "blind", "fresh", "challenge", "switches", "paired", "release"], help="routing 默认 pilot，共 24 题")
    parser.add_argument("--compare-auto", action="store_true", help="固定第一个模型默认档，另用完整候选池运行自动策略")
    parser.add_argument("--catalog-lock", type=Path, help="版本实测的服务地址、IDE 与候选目录快照")
    parser.add_argument("--save-catalog", action="store_true", help="与 --list-models 和 --model 合用，仅保存指定候选")
    parser.add_argument("--compare-trial", choices=(1, 2, 3), type=int, help="四组交错对照中的试次")
    parser.add_argument("--strategy", action="append", choices=["fixed", "legacy", "risk", "adaptive", "before", "before_risk"],
                        help="routing 的固定模型、旧自动、新自动和允许升级的新自动，可重复，默认 fixed")
    parser.add_argument("--evidence", type=Path, help="由完整开发集生成的候选统计，仅用于 routing 验收")
    parser.add_argument("--case", action="append", help="只测指定题，可重复传入")
    parser.add_argument("--budget", help="所有模型及重复轮次共用的预算，百炼为人民币，其他为美元")
    for kind in ("input", "output", "cached"):
        parser.add_argument(f"--{kind}-rate", help="手动覆盖每百万 token 单价，仅用于单模型")
    parser.add_argument("--output", type=Path, help="build/eval/ 下的新 .json 文件，自动生成同名 .md 报告")
    args = parser.parse_args(argv)
    # Only the 1.1 controller can supply a verified block. No public flag bypasses the legacy comparison guards.
    args.acceptance = acceptance
    if acceptance and (not args.compare_auto or args.suite != "routing" or args.split != "release" or not args.compare_trial):
        parser.error("1.1 对照仅接受完整的 release 试次")
    folder = Path("build/eval")
    if args.output is None:
        args.output = folder / datetime.now().strftime("results-%Y%m%d-%H%M%S-%f.json")
    if args.output.suffix != ".json" or args.output.parent.resolve() != folder.resolve():
        parser.error("--output 必须位于 build/eval/ 且使用 .json 扩展名")
    if any(f.exists() or f.is_symlink() for f in (args.output, args.output.with_suffix(".md"))):
        parser.error("报告路径已存在，请换一个文件名")
    if args.repeat < 1 or args.repeat > 100:
        parser.error("重复次数范围为 1 至 100")
    if args.case and len(set(args.case)) != len(args.case):
        parser.error("重复的题号，请使用 --repeat")
    args.bank = standard
    if args.suite != "routing" and (args.split or args.strategy or args.evidence or args.parallel > 1 and not args.compare_auto
                                    or args.effort_map or args.resume):
        parser.error("分卷、策略和校准数据只用于 routing")
    if args.save_catalog and (not args.list_models or args.live not in MATRIX_BASES or not args.model or args.budget):
        parser.error("保存目录仅用于 OpenRouter、OpenAI 或 DeepSeek 的 --list-models --model，无推理预算")
    if args.catalog_lock and not (args.compare_auto and args.live):
        parser.error("候选目录锁仅用于版本实测")
    if args.compare_trial is not None and not args.compare_auto:
        parser.error("比较试次只用于版本对照")
    if args.split == "release" and (not args.compare_auto or args.case or args.repeat != 1 or args.max_rounds != 6):
        parser.error("验收卷需完整双组、六轮上限，每次执行一个完整试次")
    if args.compare_auto:
        providers = (None, *MATRIX_BASES) if acceptance else (None, "openrouter")
        if ((args.suite == "routing" and args.split != "release") or args.live not in providers
                or args.strategy or (args.effort and not acceptance) or args.input_rate or args.verify_models or args.list_models
                or args.evidence or args.resume or args.live and (not args.catalog_lock or not args.budget)):
            parser.error("--compare-auto 只用于普通卷及 release 卷，默认档、冻结 OpenRouter 目录与预算或离线回放")
        args.strategy = ["fixed", "adaptive"]
    args.strategy = args.strategy or ["fixed"]
    if len(set(args.strategy)) != len(args.strategy):
        parser.error("不能重复传入相同策略")
    if args.suite == "routing":
        import routing_suite
        args.bank = routing_suite
        args.split = args.split or "pilot"
        if args.evidence and args.split not in ("holdout", "blind", "fresh", "challenge", "switches", "paired"):
            parser.error("仅在封存验收时载入已冻结的开发集统计")
        if args.split == "paired" and args.live:
            if (args.live != "openrouter" or args.case or args.repeat != 6 or not args.evidence or
                    args.resume or args.strategy != ["fixed"]):
                parser.error("同源纠错对照仅接受 OpenRouter、完整新卷、6 次独立起点、冻结校准和内置三组策略")
            args.strategy = ["delayed", "immediate", "keep"]
        baseline = {"before", "before_risk"}
        if baseline.intersection(args.strategy) and (args.split != "blind" or not args.live):
            parser.error("上版决策仅用于新封存卷实测")
        required = {"fixed", "legacy", "risk", "adaptive"}
        if args.split == "blind":
            required.update(baseline)
        if args.split == "fresh":
            required = {"fixed", "adaptive"}
        if args.split == "challenge":
            required = {"fixed", "risk", "adaptive"}
        if args.split == "switches" and (args.live != "openrouter" or args.case or args.repeat != 9 or
                                         not args.evidence or set(args.strategy) != {"risk", "adaptive"}):
            parser.error("升级复测仅接受 OpenRouter、两组同首选策略、9 次重复和冻结校准文件")
        if args.live and args.split in ("holdout", "blind", "fresh", "challenge") and (args.case or args.repeat != 3 or not args.evidence or
                set(args.strategy) != required):
            parser.error("真实封存验收需完整策略、3 次重复、开发集校准文件和整卷")
    elif args.suite == "engineering":
        import engineering
        args.bank = engineering
    elif args.suite == "context":
        import context_suite
        args.bank = context_suite
    if args.case and not set(args.case) <= args.bank.cases.keys():
        parser.error("题号不在所选题库中，可选题号为 " + ", ".join(args.bank.cases))
    if args.workspace is not None and (args.live != "bailian" or not re.fullmatch("[a-zA-Z0-9-]{1,63}", args.workspace)
                                       or args.workspace.startswith("sk-")):
        parser.error("请指定北京地域的业务空间 ID")
    if args.verify_models and (args.live != "openrouter" or args.list_models or args.case or args.budget):
        parser.error("--verify-models 单独与 --live openrouter 使用，可指定 --model，每次最多 6 个模型")
    if not args.live and (args.model or args.effort or args.list_models):
        parser.error("--model、--list-models 和 --effort 仅用于 --live")
    if args.live and args.replay:
        parser.error("真实评测不能混用回放")
    args.models = [m.strip() for group in args.model or [] for m in group.split(",")] if args.live else args.replay or ["scripted"]
    if args.compare_auto and len(args.models) < 2:
        parser.error("自动对照需明确提供至少两个候选，首个为固定参照")
    if any(not valid_id(m) for m in args.models) or len(set(args.models)) != len(args.models):
        parser.error("无效或重复的模型 ID")
    rates = (args.input_rate, args.output_rate, args.cached_rate)
    if any(v is not None for v in rates) and (None in rates[:2] or
            any(not re.fullmatch(r"[0-9]{1,7}(?:\.[0-9]{1,8})?", v) for v in rates if v is not None)):
        parser.error("请同时设置输入和输出单价，使用非负十进制数")
    if args.budget is not None and not valid_budget(args.budget):
        parser.error("预算必须为正十进制数，最多八位小数")
    args.levels = None
    if args.effort_map:
        if (args.split != "dev" or args.strategy != ["fixed"] or args.live not in MATRIX_BASES or args.effort
                or args.input_rate or args.list_models or args.verify_models or not args.models):
            parser.error("档位组合仅用于已选定模型、自动计价的 OpenAI、DeepSeek 或 OpenRouter 固定模型开发卷")
        args.levels = json.loads(args.effort_map.read_text())
        if not valid_levels(args.levels, args.models):
            parser.error("档位组合需匹配所选模型并使用非重复的明确档位")
    if args.resume and (args.live not in MATRIX_BASES or not (args.levels or args.evidence) or not args.budget or args.case):
        parser.error("续跑需指定整卷、总预算以及开发档位或封存配置")
    if not args.live and args.input_rate is None:
        args.input_rate, args.output_rate, args.cached_rate = "1", "2", "0.5"
    return args


def valid_levels(levels, models):
    return (isinstance(levels, dict) and levels.keys() == set(models) and all(
        isinstance(v, list) and v and all(isinstance(x, str) and x in
            ("none", "minimal", "low", "medium", "high", "xhigh", "max") for x in v)
        and len(v) == len(set(v)) for v in levels.values()))


def valid_budget(value):
    return re.fullmatch(r"[0-9]{1,7}(?:\.[0-9]{1,8})?", value) and float(value) > 0


def catalog(env, props):
    cp = os.pathsep.join([env["EVAL_RUNNER"], env["CODETWILL_TEST_JAR"], env["EVAL_CP"]])
    result = subprocess.run(["java", *props, "-cp", cp, "sandbox.ListModels"], env=env, capture_output=True, text=True)
    if result.returncode:
        sys.exit(result.stderr.strip().splitlines()[-1] if result.stderr.strip() else "模型目录获取失败")
    models = [entry for entry in json.loads(result.stdout) if valid_id(entry["id"])]
    return models


def select_models(args, models):
    if not models:
        if args.live == "openrouter":
            sys.exit("当前目录没有可选的文本模型，请检查服务权限并刷新。")
        sys.exit("没有可用文本模型。")
    if args.models and not args.list_models:
        allowed = {entry["id"]: entry for entry in models}
        if any(model not in allowed for model in args.models):
            sys.exit("有模型不在当前服务目录中，整批未发起推理。请刷新列表并核对模型 ID。")
        if args.levels:
            for model, levels in args.levels.items():
                item = allowed[model]
                if (item["base"] != MATRIX_BASES[args.live] or
                        not set(levels) <= {x.lower() for x in item["features"]["efforts"]}):
                    sys.exit("候选地址或思考档位与当前目录不符，整批未发起推理。")
        return
    print("当前时段、1024 个输入 Token 所属档位 · 每百万 Token 输入 / 输出单价")
    for number, entry in enumerate(models, 1):
        price = f"{entry['currency']} {entry['input']} / {entry['output']}" if "input" in entry else "无已知预估价"
        print(number, entry["id"], price)
    print(f"共 {len(models)} 个模型，其中 {sum('input' in m for m in models)} 个有可用参考单价。")
    if args.list_models:
        return
    selected = input("选择模型序号，用逗号分隔，留空取消 > ").replace("，", ",").split(",")
    if not all(i.strip().isascii() and i.strip().isdigit() and 1 <= int(i) <= len(models) for i in selected):
        sys.exit("没有选择有效模型，已取消。")
    args.models = list(dict.fromkeys(models[int(i)-1]["id"] for i in selected))


def switch_cases(tasks):
    # Fixed before grading. Never condition the comparison on failure or a realized model change.
    return [t for t in tasks if t["split"] == "challenge" and
            (t["group"] == "refactor" or t["group"] == "fix" and t["risk"] == "high")]


def fresh_catalog(evidence, args):
    # The same completed dev batch drives both plugin binaries. GLM remains routable.
    if hashlib.sha256(evidence).hexdigest() != "70d057ded3b0b0f07580814b687104908676c2a7de62b8ecb09307ab76411be2":
        raise ValueError("开发卷校准快照不匹配")
    lock = json.loads(evidence)["freeze"]
    if (args.live != lock["backend"] or args.max_rounds != lock["maxRounds"] or args.effort or args.input_rate
            or [m["id"] for m in lock["catalog"]] != args.models):
        raise ValueError("服务、模型、档位或轮次不匹配")
    controls = {lock["best"], "deepseek/deepseek-v4.1-flash-1214"}
    return lock, {m: [lock["selected"][m]] if m in controls else [] for m in args.models}


def previous_policy(evidence, args, tasks):
    # Only this exact, previously completed development batch may cross the version boundary.
    from routing_report import BEFORE_SHA
    payload = Path("benchmarks/routing-v3/before.json").read_bytes()
    previous = json.loads(payload)
    fields = ("mode", "prompt", "history", "current", "attachments")
    inputs = {t["id"]: {k: t[k] for k in fields if k in t} for t in tasks}
    lock = json.loads(evidence)["freeze"]
    if (hashlib.sha256(payload).hexdigest() != BEFORE_SHA
            or hashlib.sha256(evidence).hexdigest() != previous["evidence"]
            or hashlib.sha256(json.dumps(inputs, sort_keys=True).encode()).hexdigest() != previous["inputs"]
            or lock["pluginSha256"] != previous["plugin"] or lock["maxRounds"] != args.max_rounds
            or args.live != lock["backend"] or args.effort or args.input_rate
            or [m["id"] for m in lock["catalog"]] != args.models):
        raise ValueError("上版路由、候选池、校准或试题不一致")
    return lock, payload


def frozen_catalog(proof, args, protocol, plugin_sha):
    lock = proof["freeze"]
    profiles = proof["profiles"]
    effort = args.effort or ("none" if args.live == "deepseek" else "default")
    levels = {m: [effort] for m in args.models}
    if "matrix" in lock:
        levels = lock["matrix"]
        if (args.live not in MATRIX_BASES or lock["base"] != MATRIX_BASES[args.live]
                or args.effort or not valid_levels(levels, args.models)
                or set(lock["selected"]) != set(args.models)
                or any(lock["selected"][m] not in levels[m] for m in args.models)
                or any(p["trials"] != 3 for p in profiles)
                or any(not set(levels[m["id"]]) <= {x.lower() for x in m["efforts"]} for m in lock["catalog"])):
            raise ValueError("冻结的候选档位不一致")
        effort = "matrix"
    backend = "compatible" if args.live == "openai" else args.live
    dev = [t for t in args.bank.cases.values() if t["split"] == "dev"]
    suite = protocol.copy()
    for name in sorted({p for task in dev for p in task["sources"]}):
        suite.update(args.bank.sources[name].encode("utf-8"))
    if (type(proof["version"]) is not int or proof["version"] != 1 or proof["split"] != "dev"
            or proof["suite"] != suite.hexdigest() or lock["protocol"] != protocol.hexdigest()
            or lock["backend"] != args.live or not isinstance(lock["base"], str) or not lock["base"].strip()
            or lock["pluginSha256"] != plugin_sha or lock["maxRounds"] != args.max_rounds or args.max_rounds != 6
            or lock["effort"] != effort or len(set(args.models)) < 2
            or [m["id"] for m in lock["catalog"]] != args.models):
        raise ValueError("冻结配置不一致")
    required = {(model, level, t["group"]) for model in args.models for level in levels[model] for t in dev}
    if (len(profiles) != len(required) or {(p["model"], p["effort"], p["kind"]) for p in profiles} != required
            or len({p["trials"] for p in profiles}) != 1):
        raise ValueError("校准分组不完整或重复次数不一致")
    for p in profiles:
        if (p["backend"] != backend or p["base"] != lock["base"]
                or type(p["count"]) is not int or p["count"] != 12
                or type(p["trials"]) is not int or p["trials"] not in (1, 3)):
            raise ValueError("校准样本与冻结配置不一致")
    return lock


def resume_keys(prior, expected, args, tasks):
    from routing_report import interruption, validate_route
    # Catalog checks stop between tasks. Never silently retry a billed failure.
    reason = prior.get("stopReason")
    records = dict(prior, stopReason=None) if reason in ("catalog_unavailable", "catalog_changed") else prior
    if (any(prior.get(k) != v for k, v in expected.items()) or interruption(records)
            or [m["id"] for m in prior["catalog"]] != args.models
            or prior["repeat"] > args.repeat or not set(prior["planned"]) <= {t["id"] for t in tasks}):
        raise ValueError("续跑版本、题集、计费状态或候选不匹配")
    groups = [(m, level, s) for s in args.strategy for m, level in (
        [(m, level) for m in args.models for level in args.levels[m]] if s == "fixed" else [("auto-" + s, "auto")])]
    if [(r["model"], r["effort"], r["strategy"]) for r in prior["runs"]] != groups:
        raise ValueError("续跑的模型、档位或策略顺序不一致")
    skip = set()
    paid = Decimal(0)
    for i, run in enumerate(prior["runs"]):
        for case in run["cases"]:
            key = f'{i} {case["trial"]} {case["id"]}'
            m = case["metrics"]
            validate_route(run, m, set(args.models))
            if (key in skip or case["id"] not in prior["planned"] or case["trial"] not in range(1, prior["repeat"] + 1)
                    or case.get("reason") == "pending_tests" or type(case["passed"]) is not bool
                    or m.get("cost") is None or m["cost"] < 0
                    or m["cost"] != sum(t["charge"]["amount"] for t in m["traces"])
                    or any(t["charge"]["currency"] != expected["currency"] for t in m["traces"])):
                raise ValueError("续跑记录重复、未判分或计费不一致")
            paid += m["cost"]
            skip.add(key)
    if paid != prior["knownSpend"] or paid >= Decimal(args.budget):
        raise ValueError("续跑累计费用不匹配或已无预算")
    return skip


def grade_routing(candidate, key):
    import routing_suite
    import routing_checks
    files = json.loads(candidate.read_text())
    reason, checks = routing_checks.grade(key, files["files"], files["answer"])
    task = routing_suite.cases[key]
    required = {c.rsplit(":", 1)[0] for c in task["citations"]}
    extra = dict(checks=checks)
    if required:
        extra["sourceCoverage"] = len(required.intersection(files["sources"])) / len(required)
        if not reason and extra["sourceCoverage"] < 1:
            reason = "missing_source"
    if required and task["split"] == "release":
        covered = sorted(set(task["citations"]).intersection(files["locations"]))
        extra["coveredLines"] = covered
        if not reason and len(covered) != len(task["citations"]):
            reason = "missing_line"
    return reason, extra


def watch_progress(root, runner, timeout, workers, pending):
    # The IDE appends only completed records, after the candidate has been written.
    deadline = time.monotonic() + timeout
    journal = root / "progress.jsonl"
    offset = 0
    while True:
        done = runner.poll() is not None
        if journal.exists():
            with journal.open("rb") as stream:
                stream.seek(offset)
                for line in stream:
                    if not line.endswith(b"\n"):
                        break
                    i, case = json.loads(line)
                    offset = stream.tell()
                    if case.get("reason") == "pending_tests":
                        candidate = root / f'candidate-{i}-{case["trial"]}-{case["id"]}.json'
                        pending[candidate] = workers.submit(grade_routing, candidate, case["id"])
        if done:
            return
        if time.monotonic() >= deadline:
            raise subprocess.TimeoutExpired("codeTwillEval", timeout)
        time.sleep(1)


def run_count(args):
    fixed = sum(map(len, args.levels.values())) if args.levels else len(args.models)
    if args.compare_auto:
        fixed = 1
    elif args.split in ("fresh", "challenge"):
        fixed = 2
    return sum(fixed if s == "fixed" else 1 for s in args.strategy)


def suite_hash(bank, name, comparison, paired):
    suite = hashlib.sha256(Path("tests/eval/Evaluation.kt").read_bytes())
    suite.update(Path(bank.__file__).read_bytes())
    if comparison:
        suite.update(Path("tests/eval/BudgetProbe.java").read_bytes())
    if name in ("engineering", "context"):
        suite.update(Path("tests/eval/java_checks.py").read_bytes())
    if name == "context":
        suite.update(Path("tests/eval/context_checks.py").read_bytes())
    if name == "routing":
        for path in sorted(Path("tests/eval/routing").glob("*.py")) + [
                Path("tests/eval/routing_checks.py"), Path("tests/eval/context_checks.py"), Path("tests/eval/java_checks.py")]:
            suite.update(path.read_bytes())
        for path in (Path("scripts/eval.py"), Path("scripts/compare-evals.py"), Path("scripts/routing_report.py")):
            suite.update(path.read_bytes())
        if paired:
            suite.update(Path("tests/eval/Paired.kt").read_bytes())
            suite.update(Path("scripts/paired_report.py").read_bytes())
    return suite


def run(args, root, stack, *, credential=None):
    env = os.environ.copy()
    if args.acceptance:
        env.pop("CODETWILL_EVAL_KEY", None)
        key = credential or ""
    else:
        key = env.pop("CODETWILL_EVAL_KEY", "").strip()
    config = {"backend": args.live or "scripted", "workspace": args.workspace}
    props = [f"-Deval.{k}={v}" for k, v in config.items() if v is not None]
    bank = args.bank
    tasks = [bank.cases[name] for name in (args.case or bank.cases)]
    routing = args.suite == "routing"
    if routing and not (args.list_models or args.verify_models):
        import routing_checks
        if args.split == "switches":
            chosen = switch_cases(tasks)
        else:
            chosen = [t for t in tasks if (t["pilot"] if args.split == "pilot" else t["split"] == args.split)]
        if not chosen or args.case and len(chosen) != len(tasks):
            sys.exit("指定题号不在当前分卷中。")
        tasks = chosen
        if args.evidence and args.evidence.stat().st_size > 4_000_000:
            sys.exit("校准文件过大。")
        if args.split == "pilot" and not args.case and len(tasks) != 24:
            sys.exit("试跑分卷题数不完整。")
        routing_checks.preflight(tasks)
        if args.split == "paired" and args.live:
            props.append("-Deval.paired=true")
        strategies = args.strategy + (["keep"] if args.acceptance else [])
        props += ["-Deval.suite=routing", "-Deval.strategies=" + ",".join(strategies)]
        if args.acceptance:
            props.append("-Deval.acceptance=true")
    if args.compare_auto:
        probe = Path(env["EVAL_RUNNER"]).resolve().with_name("probe.jar")
        props += ["-Deval.comparison=true", f"-Deval.trial={args.compare_trial or 1}", f"-javaagent:{probe}"]
        if not routing:
            props.append("-Deval.strategies=" + ",".join(args.strategy))
        if args.catalog_lock:
            shutil.copyfile(args.catalog_lock, root / "frozen-catalog.json")
    export_edits = args.suite in ("engineering", "context")
    if export_edits and not (args.list_models or args.verify_models):
        if args.suite == "context":
            import context_checks
            context_checks.preflight(tasks)
        else:
            from java_checks import check_candidate, preflight
            preflight()
        # The IDE's engineering path exports proposed files and scores citations in place.
        props.append("-Deval.suite=engineering")
    if args.live:
        if not args.models and not args.list_models and not args.verify_models and not sys.stdin.isatty():
            sys.exit("请指定 --model 或在交互终端选择模型。")
        if args.live != "ollama":
            if not key and sys.stdin.isatty() and not args.acceptance:
                key = getpass.getpass(f"{args.live} API Key: ").strip()
            if not key:
                sys.exit("缺少 CODETWILL_EVAL_KEY，未请求模型。")
            if args.live == "bailian" and key.startswith("sk-sp-"):
                sys.exit("请使用百炼通用 API Key，不能使用 Coding Plan。")
            env["CODETWILL_EVAL_KEY"] = key
        if args.verify_models:
            cp = os.pathsep.join([env["EVAL_RUNNER"], env["CODETWILL_TEST_JAR"], env["EVAL_CP"]])
            result = subprocess.run(["java", "-cp", cp, "sandbox.VerifyModels", *args.models], env=env)
            if result.returncode:
                sys.exit(result.returncode)
            return None
        if args.list_models or not args.models or args.live == "openrouter" or routing:
            available = catalog(env, props)
            if args.save_catalog:
                rows = {row["id"]: row for row in available}
                if not args.models or any(m not in rows or "input" not in rows[m] or "output" not in rows[m]
                                          or rows[m]["features"].get("publicCatalog") for m in args.models):
                    sys.exit("候选不在目录或无法计价，未请求推理。")
                snapshot = dict(base=rows[args.models[0]]["base"], catalog=[rows[m]["features"] for m in args.models])
                with args.output.open("x") as out:
                    json.dump(snapshot, out, indent=2)
                print("候选目录已保存，未请求推理。", args.output)
                return None
            select_models(args, available)
            if args.list_models:
                return None
            if (routing or args.compare_auto) and args.live != "ollama" and not args.input_rate:
                if any("input" not in row or "output" not in row for row in available if row["id"] in args.models):
                    sys.exit("候选中有模型缺少可用单价，未发起推理。")
        if len(args.models) > 1 and args.input_rate is not None:
            sys.exit("多模型实测请使用自动定价，无法对全部模型套用同一手动单价。")
        total = len(tasks) * run_count(args) * args.repeat
        if args.split == "paired":
            # Three independent continuations per eligible failure, with a shared prefix.
            total *= 3
        maximum = total * args.max_rounds + (len(tasks) * (args.max_rounds - 2) if args.acceptance else 0)
        print(f"{args.live} · {', '.join(args.models)} · {total} 项任务 · 最多 {maximum} 次模型请求", flush=True)
        if args.live != "ollama" and not args.budget:
            if not sys.stdin.isatty():
                sys.exit("非交互批量实测请用 --budget 指定预算，未请求推理。")
            unit = "CNY" if args.live == "bailian" else "USD"
            args.budget = input(f"本批预算（{unit}，留空取消，估算不保证实际扣费上限）> ").strip()
            if not valid_budget(args.budget):
                sys.exit("未设置有效预算，已取消。")
    else:
        print("离线回放，响应、价格与 token 用量均为模拟值。", flush=True)
        server = stack.enter_context(ThreadingHTTPServer(("127.0.0.1", 0), Replay))
        server.suite = bank
        server.drop_first = "dropped-first" in args.models
        server.requests = itertools.count()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        stack.callback(server.shutdown)
        props.append(f"-Deval.port={server.server_port}")
    home = Path(os.environ["PYCHARM_HOME"]).absolute()
    product = json.loads((home / "Resources/product-info.json").read_text())
    report = root / "report.json"
    lib = Path(env["CODETWILL_TEST_JAR"])
    for name, jar in (("Assistant", lib), ("Evaluation", Path(os.environ["EVAL_RUNNER"]))):
        folder = root / "plugins" / name / "lib"
        folder.mkdir(parents=True)
        shutil.copy(jar, folder)
    sample = root / "sample"
    suite = suite_hash(bank, args.suite, args.compare_auto, args.split == "paired" or args.acceptance)
    if routing:
        protocol = suite.hexdigest()
        if args.evidence:
            frozen_bytes = args.evidence.read_bytes()
            try:
                if args.split in ("fresh", "challenge", "switches", "paired"):
                    lock, args.levels = fresh_catalog(frozen_bytes, args)
                elif args.split == "blind":
                    lock, previous = previous_policy(frozen_bytes, args, tasks)
                    (root / "previous.json").write_bytes(previous)
                    suite.update(previous)
                else:
                    lock = frozen_catalog(json.loads(frozen_bytes), args, suite, hashlib.sha256(lib.read_bytes()).hexdigest())
            except (KeyError, TypeError, ValueError):
                sys.exit("冻结的开发卷、插件、策略或候选与本批不符，未发起推理。")
            (root / "evidence.json").write_bytes(frozen_bytes)
            if "matrix" in lock and args.levels is None:
                args.levels = {m: [lock["selected"][m]] for m in args.models}
            (root / "frozen-catalog.json").write_text(json.dumps({k: lock[k] for k in ("base", "catalog", "ide") if k in lock}))
        if args.levels:
            (root / "levels.json").write_text(json.dumps(args.levels))
        visible = [{k: t[k] for k in ("id", "prompt", "mode", "current", "attachments", "history") if k in t}
                   | dict(sources=[], citations=[], edits=[], group="task") for t in tasks]
        # A partial first pass must see exactly the same searchable workspace as the full split.
        split = "challenge" if args.split == "switches" else args.split
        workspace = [t for t in bank.cases.values() if t["split"] == split] if args.levels else tasks
        allowed = {name for t in workspace for name in t["sources"]}
        if args.split == "release":
            (root / "source-list.txt").write_text("\n".join(sorted(allowed)))
        for module in bank.dependencies:
            (sample / module).mkdir(parents=True, exist_ok=True)
    else:
        visible = [dict(t, mode="ask" if t["group"] in ("locate", "retrieval") else "edit") for t in tasks]
    (root / "tasks.json").write_text(json.dumps(visible))
    for name, content in sorted(bank.sources.items()):
        if routing and name not in allowed:
            continue
        dest = sample / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(content, encoding="utf-8")
        suite.update(dest.read_bytes())
    modules(sample, bank.dependencies if export_edits or routing else None)
    prior = None
    if args.resume:
        backup = args.resume.read_bytes()
        prior = json.loads(backup, parse_float=Decimal)
        expected = dict(backend=args.live, split=args.split, mode="live", maxRounds=args.max_rounds,
                        matrix=args.levels, suiteVersion=suite.hexdigest(), protocol=protocol, currency="USD",
                        pluginSha256=hashlib.sha256(lib.read_bytes()).hexdigest(),
                        evidenceVersion=hashlib.sha256(frozen_bytes).hexdigest() if args.evidence else "bundled")
        if args.split == "blind":
            expected["baselineVersion"] = hashlib.sha256(previous).hexdigest()
        skip = resume_keys(prior, expected, args, tasks)
        props.append(f'-Deval.previous={prior["knownSpend"]}')
        (root / "skip.txt").write_text("\n".join(skip))
        if not args.evidence:
            (root / "frozen-catalog.json").write_text(json.dumps({k: prior[k] for k in ("base", "catalog", "ide")}, default=float))
        prior = json.loads(backup)
        print(f"复用 {len(skip)} 项，剩余 {total - len(skip)} 项", flush=True)
    config = {"models": ",".join(args.models), "parallel": args.parallel, "effort": args.effort, "rounds": args.max_rounds,
              "input": args.input_rate, "output": args.output_rate, "cached": args.cached_rate,
              "budget": args.budget, "repeat": args.repeat}
    props += [f"-Deval.{name}={v}" for name, v in config.items() if v is not None]
    cmd = ide_command(home, product, root, report, "codeTwillEval", props)
    interrupted = None
    pending = {}
    timeout = 120 + 310 * total * args.max_rounds if args.live else 300
    try:
        with subprocess.Popen(cmd, cwd=root, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as runner:
            try:
                if routing:
                    workers = stack.enter_context(ThreadPoolExecutor(max_workers=min(2, args.parallel)))
                    watch_progress(root, runner, timeout, workers, pending)
                if runner.wait(timeout=timeout):
                    interrupted = "runner_error"
            finally:
                if runner.poll() is None:
                    runner.kill()
    except (subprocess.TimeoutExpired, KeyboardInterrupt):
        interrupted = "interrupted"
    if (root / "failure.txt").exists():
        print("沙箱中断", (root / "failure.txt").read_text(), file=sys.stderr)
    if not report.is_file():
        if args.evidence:
            sys.exit("冻结目录或价格未通过复核，或沙箱启动失败。没有可用验收记录。")
        sys.exit("沙箱没有产生记录，检查模型的思考档位、PyCharm 环境或中断状态。")
    data = json.loads(report.read_text())
    if routing:
        if interrupted and (root / "progress.jsonl").exists():
            for r in data["runs"]:
                r["cases"].clear()
            with (root / "progress.jsonl").open("rb") as journal:
                for line in journal:
                    if line.endswith(b"\n"):
                        i, case = json.loads(line)
                        data["runs"][i]["cases"].append(case)
            # An interrupted request may have been billed after the last snapshot.
            data.pop("knownSpend", None)
        data["split"] = args.split
        if args.split == "blind" and args.evidence:
            data["baselineVersion"] = hashlib.sha256(previous).hexdigest()
        if args.levels:
            data["matrix"] = args.levels
        if prior:
            for run_data, old in zip(data["runs"], prior["runs"]):
                run_data["cases"][:0] = old["cases"]
        data["protocol"] = protocol
        data["pricingVersion"] = hashlib.sha256(json.dumps(data["catalog"], sort_keys=True).encode()).hexdigest()
        data["evidenceVersion"] = hashlib.sha256(frozen_bytes).hexdigest() if args.evidence else "bundled"
        for run_data in data["runs"]:
            for case in run_data["cases"]:
                t = bank.cases[case["id"]]
                case.update({k: t[k] for k in ("group", "language", "risk", "family")})
    if export_edits or routing:
        for i, run_data in enumerate(data["runs"]):
            for case in run_data["cases"]:
                if case.get("reason") != "pending_tests":
                    continue
                key, trial = case["id"], case["trial"]
                candidate = root / f"candidate-{i}-{trial}-{key}.json"
                if routing:
                    reason, extra = pending[candidate].result() if candidate in pending else grade_routing(candidate, key)
                    case.update(extra)
                elif args.suite == "context":
                    reason, case["checks"] = context_checks.grade(key, json.loads(candidate.read_text()))
                else:
                    reason = check_candidate(key, json.loads(candidate.read_text()))
                case["passed"] = reason is None
                if reason:
                    case["reason"] = reason
                else:
                    del case["reason"]
    if interrupted:
        data["stopReason"] = interrupted
    data["suite"] = args.suite
    data["zipSha256"] = env["CODETWILL_TEST_SHA"]
    if args.compare_auto:
        data["pricingVersion"] = hashlib.sha256(json.dumps(data["catalog"], sort_keys=True).encode()).hexdigest()
        data["evidenceVersion"] = "bundled"
        data["comparisonTrial"] = args.compare_trial or 1
        data["parallel"] = args.parallel
        if args.acceptance:
            branch = data["runs"].pop()
            if branch["strategy"] != "keep":
                raise ValueError("缺少原模型分支")
            data["branches"] = branch["cases"]
    data["suiteVersion"] = suite.hexdigest()
    data["pluginSha256"] = hashlib.sha256((root / "plugins/Assistant/lib/assistant.jar").read_bytes()).hexdigest()
    return data


def result_status(data):
    # The report validator checks case identities. A partial/empty or unaccounted batch cannot pass.
    total = len(data["planned"]) * data.get("repeat", 1)
    if data.get("stopReason") or not total or not data["runs"]:
        return 3
    paired = data.get("split") == "paired" and data["mode"] == "live"
    failed = False
    for run in data["runs"]:
        if not run["cases"] or (not paired and len(run["cases"]) != total):
            return 3
        for case in run["cases"]:
            failed |= not case["passed"]
            if data["mode"] == "live" and data.get("backend") != "ollama" and case["metrics"].get("cost") is None:
                return 3
    return int(failed)


def main():
    args = arguments()
    args.output.parent.mkdir(exist_ok=True, parents=True)
    with ExitStack() as stack:
        root = Path(stack.enter_context(tempfile.TemporaryDirectory(dir=Path.cwd() / "build/eval")))
        data = run(args, root, stack)
    if data is None:
        return 0
    with args.output.open("x", encoding="utf-8") as output:
        json.dump(data, output, ensure_ascii=False, indent=2)
        output.write("\n")
    print("JSON", args.output, flush=True)
    compare = subprocess.run([sys.executable, "-B", "scripts/compare-evals.py", "--markdown", args.output.with_suffix(".md"), args.output],
                   check=False)
    if compare.returncode:
        return compare.returncode
    return result_status(data)


if __name__ == "__main__":
    sys.exit(main())
