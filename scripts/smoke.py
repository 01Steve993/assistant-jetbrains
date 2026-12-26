"""Start each local macOS IDE with private paths and a test-only ApplicationStarter."""
from pathlib import Path
import json
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Model(BaseHTTPRequestHandler):
    def do_GET(self):
        assert self.path == "/v1/models"
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b'{"data":[{"id":"gpt-6.3-astra","name":"GPT-6.3 Astra"},{"id":"another"}]}')

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/v1/chat/completions":
            messages = body["messages"]
            prompt = messages[-1]["content"]
            edit = "EDIT MODE." in messages[0]["content"]
            naming = "New conversation." in messages[0]["content"]
            assert "PRIVATE_FIXTURE" not in prompt and ".env" not in prompt
            assert "max_completion_tokens" in body and "max_tokens" not in body and "thinking" not in body
            if "逐行解释当前文件" in prompt:
                assert body["reasoning_effort"] == "high" and naming
            if "Where is the repository" in prompt or "Edit this file" in prompt or "New test" in prompt:
                assert body["reasoning_effort"] == "low"
            if "逐行解释当前文件" in prompt or "滚动回归" in prompt:
                assert not edit and "当前文件 @current" in prompt and "F1 app/profile.py L1-" in prompt
                def send_piece(piece, finish=None):
                    item = {"choices":[{"delta":{"content":piece},"finish_reason":finish}]}
                    self.wfile.write(("data: " + json.dumps(item) + "\n\n").encode())
                    self.wfile.flush()
                self.send_response(200)
                self.send_header("Content-Type","text/event-stream")
                self.end_headers()
                if "滚动回归" in prompt:
                    for i in range(16):
                        send_piece(f"### 第 {i} 节\n\n```python\nimport example\nprint({i})\n```\n\n")
                        time.sleep(.17)
                    send_piece("已经结束。", "stop")
                    self.wfile.write(b"data: [DONE]\n\n")
                    return
                send_piece("# 逐行解释 profile.py 的用户资料")
                send_piece("加载流程\n\n## `profile.py` 的执行流程\n\n> **说明**：这里按编辑器里的实际行号讲解。\n\n---\n\n### 一、加载用户信息\n\n```python\nfrom data.users import UserRepository\nrepo = UserRepository()")
                time.sleep(1.6)
                send_piece("\n```\n\n`pred.numpy()` 是把 PyTorch 张量（Tensor）转换成 NumPy 数组（ndarray）的方法，让张量可以在 NumPy 环境中参与运算。")
                send_piece("\n\n| 行 | 说明 |\n|---|---|\n| `import` | 引入用户仓库类 |\n\n1. **`UserRepository`** 负责读取用户信息，返回当前用户的数据。\n2. 调用 `load_user` 时，用编号筛选结果。\n\n实现细节见 `app/profile.py:1`。","stop")
                self.wfile.write(b"data: [DONE]\n\n")
                return
            if "Six turns" in prompt:
                data = {"tools":[{"tool":"search_files","query":"entry" + str(prompt.count("Tool search_files"))}]}
            elif "Invalid tool" in prompt:
                data = {"tools":[{"tool":"run_command","query":"invalid"}]}
            elif "调整两个模块的默认值" in prompt:
                assert edit and "repo." in prompt and prompt.count("F1 app/profile.py") == 1
                if "Tool search_code" not in prompt:
                    data = {"tools":[{"tool":"search_code","query":"# stable"}]}
                elif "Tool read_file" not in prompt:
                    assert "data/first.py" in prompt and "app/second.py" in prompt
                    data = {"tools":[{"tool":"read_file","query":p} for p in ("data/first.py", "app/second.py")]}
                else:
                    assert "unsaved" in prompt and "F2 data/first.py" in prompt and "F3 app/second.py" in prompt, prompt
                    data = {"summary":"### 调整两个文件中的默认值\n- 更新了 `first.py` 和 `second.py` 的声明。\n- 保留手动编辑和原来的注释。\n```python\na = 1000\nb = 2000\n```", "edits":[
                        {"op":"modify","id":i,"before":"= "+v,"after":"= "+v+"000"}
                        for i in ("F2", "F3") for v in ("1","2")]}
            elif "Where is the repository" in prompt:
                assert not edit and "当前文件 @current" in prompt and "repo." in prompt
                if "Tool find_symbol" not in prompt:
                    assert naming
                    data = {"title":"用户仓库的定义与调用","tools":[{"tool":"find_symbol","query":"UserRepository"},
                                     {"tool":"find_references","query":"Repo"}]}
                else:
                    assert not naming and "data/users.py" in prompt and "app/profile.py" in prompt
                    data = "See `data/users.py:1` and `app/profile.py:1`"
            elif "New test" in prompt:
                assert not naming and "repo." in prompt and edit and prompt.count("F1 app/profile.py") == 1
                if "Tool read_file" in prompt:
                    assert "F2 data/users.py" in prompt
                    data = {"edits":[{"op":"modify","id":"F2","before":"return str(user_id)","after":"return repr(user_id)"},
                                     {"op":"create","path":"app/tests/test_repo.py","after":"assert True\n"}]}
                else:
                    data = {"tools":[{"tool":"read_file","query":"data/users.py"}]}
            elif edit:
                assert "repo." in prompt
                data = {"edits":[{"op":"modify","id":"F1","before":"repo.","after":"repo.load()"}]}
                if "Edit this file" in prompt:
                    assert naming and len(messages) == 2
                    data["title"] = "补全仓库加载方法"
            else:
                assert "repo." in prompt and not naming
                data = "tested reply"
            raw = data if isinstance(data,str) else json.dumps(data)
            chunks = [raw[:6],raw[6:]]
            if "cancel-stream" in prompt:
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.end_headers()
                self.wfile.write(b'data: {"choices":[{"delta":{"content":"partial-output"}}]}\n\n')
                self.wfile.flush()
                time.sleep(2)
                return
            def delta(text, stop):
                choice = {"delta": {"content": text}, "finish_reason": stop}
                return "data: " + json.dumps({"choices": [choice]}) + "\n\n"
            finish = "length" if "truncated-edit" in prompt else "stop"
            answer = (delta(chunks[0], None) + delta(chunks[1], finish) + "data: [DONE]\n\n").encode()
        else:
            assert self.path == "/v1/completions"
            assert "reasoning_effort" not in body and "thinking" not in body
            assert "repo." in body["prompt"] and "suffix" in body
            assert "loadUser(" in body["prompt"] or "load_user(" in body["prompt"]
            answer = b'data: {"choices":[{"text":"load()","finish_reason":"stop"}]}\n\ndata: [DONE]\n\n'
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        self.wfile.write(answer)


def fixture(root, code):
    suffix = {"AI": "android", "IU": "idea", "PY": "pycharm"}[code]
    dest = root / "sample"
    shutil.copytree(project / "fixtures" / suffix, dest)
    (dest / ".idea").mkdir()
    for name in ("data/first.py", "app/second.py"):
        (dest / name).write_text("a = 1\n# stable\n# unchanged\nb = 2\n")
    for name in ("old", "obsolete", "moving", "caller"):
        (dest / f"data/{name}.py").write_text("from data.old import hello\n" if name == "caller" else "def hello(): return 1\n")
    (dest / "app/blocked").mkdir()
    (dest / "app/blocked/moving.py").write_text("# occupied")
    (dest / "data/.env").write_text("# stable PRIVATE_FIXTURE")
    entries = []
    for folder in ("app", "data"):
        file = f"file://$PROJECT_DIR$/{folder}/{folder}.iml"
        entries.append(f'<module fileurl="{file}" filepath="{file[7:]}" />')
        dep = '<orderEntry type="module" module-name="data" />' if folder == "app" else ""
        (dest / folder / f"{folder}.iml").write_text(f"""<module type="JAVA_MODULE" version="4">
          <component name="NewModuleRootManager" inherit-compiler-output="true">
          <content url="file://$MODULE_DIR$"><sourceFolder url="file://$MODULE_DIR$" isTestSource="false" /></content>
          <orderEntry type="sourceFolder" forTests="false" />{dep}</component></module>""")
    (dest / ".idea/modules.xml").write_text('<project version="4"><component name="ProjectModuleManager"><modules>'
                                          + "".join(entries) + '</modules></component></project>')
    source = next(p for p in (dest / "app").iterdir() if p.suffix in {".kt", ".java", ".py"} and "<caret>" in p.read_text())
    text = source.read_text()
    offset = text.index("<caret>")
    source.write_text(text.replace("<caret>", ""))
    if code == "PY":
        second = root / "alternate"
        shutil.copytree(dest, second)
        repo = second / "data/users.py"
        repo.write_text(repo.read_text().replace("user_id", "alternate_id"))
    return [f"-Dsandbox.project={dest}", f"-Dsandbox.source={source}", f"-Dsandbox.offset={offset}",
            f"-Dsandbox.endpoint=http://127.0.0.1:{server.server_port}/v1"]

project = Path.cwd()
dist = max(Path("build/distributions").glob("assistant-*.zip"), key=lambda p: p.stat().st_mtime)


def run(home):
    product = json.loads((home / "Resources/product-info.json").read_text())
    code = product["productCode"]
    launch = product["launch"][0]
    root = Path(tempfile.mkdtemp(prefix=code + "-", dir=project / "build/smoke"))
    print("Testing", product["name"], root, flush=True)
    paths = ["config", "system", "plugins", "log"]
    for name in paths:
        (root / name).mkdir()
    with zipfile.ZipFile(dist) as z:
        z.extractall(root / "plugins")
    runner = root / "plugins/SandboxTests/lib"
    runner.mkdir(parents=True)
    shutil.copy("build/smoke/test.jar", runner)
    report = root / "result.txt"
    cp = os.pathsep.join(str(home / "lib" / jar) for jar in launch["bootClassPathJarNames"])
    options = (home / "Resources" / launch["vmOptionsFilePath"]).read_text().splitlines()
    cmd = [str(home / "jbr/Contents/Home/bin/java")]
    cmd += [line for line in options if line.startswith("-") and not line.startswith("-Xmx")]
    cmd += [line.replace("$APP_PACKAGE", str(home.parent)) for line in launch["additionalJvmArguments"]]
    cmd += [f"-Didea.{name}.path={root/name}" for name in paths]
    if os.environ.get("BASIC_ONLY") != "1":
        cmd += fixture(root, code)
    headless = "false" if os.getenv("UI_SMOKE") == "1" else "true"
    cmd += ["-Xmx1600m", f"-Djava.awt.headless={headless}", f"-Didea.is.headless={headless}", "-Dsplash=false",
            "-Didea.no.platform.update=true", "-Didea.initially.ask.config=false", "-Didea.disable.statistics=true",
            f"-Didea.home.path={home}", f"-Dsandbox.report={report}", "-cp", cp, launch["mainClass"], "assistantSmoke"]
    try:
        with (root / "startup.log").open("w") as log:
            rc = subprocess.run(cmd, stdout=log, stderr=subprocess.STDOUT, timeout=140, cwd=root).returncode
    except subprocess.TimeoutExpired:
        rc = -1
    if report.exists():
        print(report.read_text()[:3800], flush=True)
    if rc or not report.exists() or not report.read_text().endswith("OK\n"):
        print((root / "startup.log").read_text(errors="replace")[-1250:], flush=True)
        return False
    shutil.rmtree(root / "system", ignore_errors=True)
    return True


with ThreadingHTTPServer(("127.0.0.1", 0), Model) as server:
    threading.Thread(target=server.serve_forever, daemon=True).start()
    from concurrent.futures import ThreadPoolExecutor
    with ThreadPoolExecutor(max_workers=2) as workers:
        results = list(workers.map(run, [Path(h).absolute() for h in sys.argv[1:]]))
    server.shutdown()
sys.exit(0 if results and all(results) else 1)
