"""Run CodeTwill tasks in a private PyCharm profile with synthetic source files only."""
import argparse
import getpass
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
from contextlib import ExitStack
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from smoke import ide_command, modules

sys.path.insert(0, str(Path("tests/eval").resolve()))
from suite import cases, sources


def scripted(prompt, faulty):
    task = next(t for t in cases.values() if prompt.endswith(t["prompt"]))
    if "Tool find_symbol" not in prompt:
        return {"title": "工程检索", "tools": [{"tool": op, "query": task["symbol"]}
                                         for op in ("find_symbol", "find_references")]}
    if task["citations"]:
        refs = task["citations"][:]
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
            before = sources[path].rstrip("\n")
            after = before
            for x in group:
                after = after.replace(x["before"], x["after"])
            if faulty and len(task["sources"]) == 1:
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
        reply = scripted(body["messages"][-1]["content"], body["model"] == "faulty")
        text = reply if isinstance(reply, str) else json.dumps(reply)
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        frames = [{"choices": [{"delta": {"content": text}, "finish_reason": "stop"}]}]
        if body["model"] != "unmetered":
            frames.append({"choices": [], "usage": {"prompt_tokens": 500, "completion_tokens": 60,
                                                    "prompt_tokens_details": {"cached_tokens": 100}}})
        for frame in frames:
            self.wfile.write(("data: " + json.dumps(frame) + "\n\n").encode())
        self.wfile.write(b"data: [DONE]\n\n")

    def log_message(self, *args):
        pass


def valid_id(name):
    return re.fullmatch(r"~?[a-zA-Z0-9][a-zA-Z0-9_/.:+-]{0,150}", name) and not name.startswith("sk-")


def arguments():
    parser = argparse.ArgumentParser(description="默认离线回放。--live 使用指定服务，可能产生费用。")
    parser.add_argument("--live", choices=["deepseek", "openai", "ollama", "bailian", "openrouter"])
    parser.add_argument("--model", action="append", help="同平台模型 ID，可重复传入或逗号分隔。省略后交互选择")
    parser.add_argument("--list-models", action="store_true", help="只获取目录，不提交推理请求")
    parser.add_argument("--workspace", help="百炼北京的业务空间 ID，可省略")
    parser.add_argument("--replay", choices=["scripted", "faulty", "unmetered"], action="append",
                        help="离线回放正确、故意错误或缺失用量的响应。可重复传入")
    parser.add_argument("--effort", choices="default none minimal low medium high xhigh max".split())
    parser.add_argument("--max-rounds", type=int, choices=range(1, 7), default=6)
    parser.add_argument("--repeat", type=int, default=1, help="每题每个模型执行次数")
    parser.add_argument("--case", choices=list(cases), action="append", help="只测指定题，可重复传入")
    parser.add_argument("--budget", help="所有模型及重复轮次共用的预算，百炼为人民币，其他为美元")
    for kind in ("input", "output", "cached"):
        parser.add_argument(f"--{kind}-rate", help="手动覆盖每百万 token 单价，仅用于单模型")
    parser.add_argument("--output", type=Path, help="build/eval/ 下的新 .json 文件，自动生成同名 .md 报告")
    args = parser.parse_args()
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
    if args.workspace is not None and (args.live != "bailian" or not re.fullmatch("[a-zA-Z0-9-]{1,63}", args.workspace)
                                       or args.workspace.startswith("sk-")):
        parser.error("请指定北京地域的业务空间 ID")
    if not args.live and (args.model or args.effort or args.list_models):
        parser.error("--model、--list-models 和 --effort 仅用于 --live")
    if args.live and args.replay:
        parser.error("真实评测不能混用回放")
    args.models = [m.strip() for group in args.model or [] for m in group.split(",")] if args.live else args.replay or ["scripted"]
    if any(not valid_id(m) for m in args.models) or len(set(args.models)) != len(args.models):
        parser.error("无效或重复的模型 ID")
    rates = (args.input_rate, args.output_rate, args.cached_rate)
    if any(v is not None for v in rates) and (None in rates[:2] or
            any(not re.fullmatch(r"[0-9]{1,7}(?:\.[0-9]{1,8})?", v) for v in rates if v is not None)):
        parser.error("请同时设置输入和输出单价，使用非负十进制数")
    if args.budget is not None and not valid_budget(args.budget):
        parser.error("预算必须为正十进制数，最多八位小数")
    if not args.live and args.input_rate is None:
        args.input_rate, args.output_rate, args.cached_rate = "1", "2", "0.5"
    return args


def valid_budget(value):
    return re.fullmatch(r"[0-9]{1,7}(?:\.[0-9]{1,8})?", value) and float(value) > 0


def catalog(env, props):
    cp = os.pathsep.join([env["EVAL_RUNNER"], "build/local/Assistant/lib/assistant.jar", env["EVAL_CP"]])
    result = subprocess.run(["java", *props, "-cp", cp, "sandbox.ListModels"], env=env, capture_output=True, text=True)
    if result.returncode:
        sys.exit(result.stderr.strip().splitlines()[-1] if result.stderr.strip() else "模型目录获取失败")
    models = [entry for entry in json.loads(result.stdout) if valid_id(entry["id"])]
    if not models:
        sys.exit("没有可用文本模型。")
    return models


def select_models(args, models):
    if args.models and not args.list_models:
        allowed = {entry["id"] for entry in models}
        missing = [model for model in args.models if model not in allowed]
        if missing:
            sys.exit("以下模型不在当前 OpenRouter 密钥的目录中，未发起推理：" + "、".join(missing))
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


def run(args, root, stack):
    env = os.environ.copy()
    key = env.pop("CODETWILL_EVAL_KEY", "").strip()
    config = {"backend": args.live or "scripted", "workspace": args.workspace}
    props = [f"-Deval.{k}={v}" for k, v in config.items() if v is not None]
    tasks = [cases[name] for name in (args.case or cases)]
    if args.live:
        if not args.models and not args.list_models and not sys.stdin.isatty():
            sys.exit("请指定 --model 或在交互终端选择模型。")
        if args.live != "ollama":
            if not key and sys.stdin.isatty():
                key = getpass.getpass(f"{args.live} API Key: ").strip()
            if not key:
                sys.exit("缺少 CODETWILL_EVAL_KEY，未请求模型。")
            if args.live == "bailian" and key.startswith("sk-sp-"):
                sys.exit("请使用百炼通用 API Key，不能使用 Coding Plan。")
            env["CODETWILL_EVAL_KEY"] = key
        if args.list_models or not args.models or args.live == "openrouter":
            select_models(args, catalog(env, props))
            if args.list_models:
                return None
        if len(args.models) > 1 and args.input_rate is not None:
            sys.exit("多模型实测请使用自动定价，无法对全部模型套用同一手动单价。")
        total = len(tasks) * len(args.models) * args.repeat
        print(f"{args.live} · {', '.join(args.models)} · {total} 项任务 · 最多 {total * args.max_rounds} 次模型请求", flush=True)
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
        threading.Thread(target=server.serve_forever, daemon=True).start()
        stack.callback(server.shutdown)
        props.append(f"-Deval.port={server.server_port}")
    home = Path(os.environ["PYCHARM_HOME"]).absolute()
    product = json.loads((home / "Resources/product-info.json").read_text())
    report = root / "report.json"
    lib = Path("build/local/Assistant/lib/assistant.jar")
    for name, jar in (("Assistant", lib), ("Evaluation", Path(os.environ["EVAL_RUNNER"]))):
        folder = root / "plugins" / name / "lib"
        folder.mkdir(parents=True)
        shutil.copy(jar, folder)
    sample = root / "sample"
    suite = hashlib.sha256(Path("tests/eval/Evaluation.kt").read_bytes())
    suite.update(Path("tests/eval/suite.py").read_bytes())
    (root / "tasks.json").write_text(json.dumps(tasks))
    for name, content in sorted(sources.items()):
        dest = sample / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(content, encoding="utf-8")
        suite.update(dest.read_bytes())
    modules(sample)
    config = {"models": ",".join(args.models), "effort": args.effort, "rounds": args.max_rounds,
              "input": args.input_rate, "output": args.output_rate, "cached": args.cached_rate,
              "budget": args.budget, "repeat": args.repeat}
    props += [f"-Deval.{name}={v}" for name, v in config.items() if v is not None]
    cmd = ide_command(home, product, root, report, "codeTwillEval", props)
    interrupted = None
    try:
        result = subprocess.run(cmd, cwd=root, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                timeout=120 + 310 * total * args.max_rounds if args.live else 300)
        if result.returncode:
            interrupted = "runner_error"
    except (subprocess.TimeoutExpired, KeyboardInterrupt):
        interrupted = "interrupted"
    if not report.is_file():
        sys.exit("沙箱没有产生记录，检查模型的思考档位、PyCharm 环境或中断状态。")
    data = json.loads(report.read_text())
    if interrupted:
        data["stopReason"] = interrupted
    data["suiteVersion"] = suite.hexdigest()
    data["pluginSha256"] = hashlib.sha256((root / "plugins/Assistant/lib/assistant.jar").read_bytes()).hexdigest()
    return data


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
    return 0 if all(case["passed"] for run in data["runs"] for case in run["cases"]) else 1


if __name__ == "__main__":
    sys.exit(main())
