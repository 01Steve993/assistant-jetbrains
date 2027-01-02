"""Start each local macOS IDE with private paths and a test-only ApplicationStarter."""
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZipFile
import json
import base64
import os
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Model(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/v1/no-fill/models":
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b'{"data":[{"id":"no-fill","capabilities":{"fim":false}}]}')
            return
        assert self.path == "/v1/models"
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b'{"data":[{"id":"gpt-6.3-astra","name":"GPT-6.3 Astra"},{"id":"another"}]}')

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path == "/v1/chat/completions":
            messages = body["messages"]
            prompt = messages[-1]["content"]
            if isinstance(prompt, list):
                assert len(prompt) == 3 and prompt[0]["type"] == "text"
                for item in prompt[1:]:
                    assert item["type"] == "image_url"
                    prefix, data = item["image_url"]["url"].split(",", 1)
                    assert prefix == "data:image/png;base64"
                    pixels = base64.b64decode(data, validate=True)
                    assert pixels.startswith(b"\x89PNG\r\n\x1a\n")
                    assert int.from_bytes(pixels[16:20], "big") == 96
                prompt = prompt[0]["text"]
                assert "Inspect pasted images" in prompt and "clipboard text" not in prompt
            edit = "EDIT MODE." in messages[0]["content"]
            naming = "New conversation." in prompt
            assert "PRIVATE_FIXTURE" not in prompt and ".env" not in prompt
            if body["model"] == "another":
                if "Mixed validation errors" not in prompt:
                    assert "Correction:" in prompt and "anchor" in prompt
                assert "max_tokens" in body
                assert "max_completion_tokens" not in body and "reasoning_effort" not in body
            else:
                assert "max_completion_tokens" in body and "max_tokens" not in body and "thinking" not in body
            if "逐行解释当前文件" in prompt:
                assert body["reasoning_effort"] == "high" and naming
                assert "F1 app/profile.py L1-L3" in prompt and "def profile" not in prompt
                assert prompt.split("用户要求")[-1].strip().startswith("app/profile.py#1-3 逐行解释")
                assert prompt.count("UserRepository") == 1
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
                send_piece("\n\n### 什么时候可以调用 `.numpy()`\n\n`.numpy()` 有限制条件。\n\n| 条件 | 说明 |\n|---|---|\n| 不要求梯度 | `requires_grad=False` |\n| 在 CPU 上 | 先调用 `.cpu()` |\n\n本例可以直接转换。")
                send_piece("\n\n| 行 | 说明 |\n|---|---|\n| `import` | 引入用户仓库类 |\n\n1. **`UserRepository`** 负责读取用户信息，返回当前用户的数据。\n2. 调用 `load_user` 时，用编号筛选结果。\n\n实现细节见 `app/profile.py:1`。","stop")
                self.wfile.write(b"data: [DONE]\n\n")
                return
            if "Route small question" in prompt:
                assert body["model"] == "gpt-5.4-mini" and body["reasoning_effort"] == "none"
                data = "Light model answered"
            elif "Inspect pasted images" in prompt:
                assert isinstance(messages[-1]["content"], list)
                assert "app/second.py" in prompt and "# stable" in prompt and "/Users/" not in prompt
                data = "Received two images"
            elif "Check no image replay" in prompt:
                assert all(isinstance(m["content"], str) for m in messages) and "iVBOR" not in str(body)
                data = "No image replay"
            elif "Check external text" in prompt:
                assert "Read-only attachment: outside-sample.txt" in prompt and "read-only fixture 53" in prompt
                assert "/Users/" not in prompt and "file://" not in prompt
                data = "Read only received"
            elif "CodeTwill conversation summary" in messages[0]["content"]:
                assert "Keep rule 0" in prompt and "Most recent" not in prompt
                assert body["max_completion_tokens"] <= 2048
                data = "Always use rule zero."
            elif "入口的目标" in prompt:
                assert "Tool read_file (app/labels.py)" in prompt
                assert "Tool find_symbol (label_for)" in prompt and "Tool find_references (label_for)" in prompt
                assert "app/labels.py:5 " in prompt and "data/labels.py:3 " in prompt
                data = "`data/labels.py:3` 和 `app/labels.py:5`"
            elif "没有源码" in prompt:
                data = "I found all the callers."
            elif "`notify` 的所有调用行" in prompt:
                assert "Partial results" in prompt
                hint = prompt.partition("Correction:")[2]
                assert "app/notify.py" not in hint and "app/submit.py" not in hint
                data = "部分结果 `app/submit.py:2`" if hint else "`app/notify.py:999`"
            elif "label_for 的声明" in prompt:
                assert "Tool find_symbol (label_for)" in prompt and "Tool find_references (label_for)" in prompt
                assert "app/labels.py:5 " in prompt and "[import] app/labels.py:1 " in prompt
                assert "data/labels.py:2 " not in prompt and "app/labels.py:6 " not in prompt
                hint = prompt.partition("Correction:")[2]
                if "data/labels.py:3" in hint and "app/labels.py:5" in hint:
                    assert "app/labels.py:1" not in hint
                    data = "`data/labels.py:3` 和 `app/labels.py:5`"
                else:
                    data = "`data/labels.py:3` 和 `app/labels.py:1`"
            elif "Confirm schedule" in prompt:
                data = "早上还是晚上？" if "Correction:" in prompt else "早上吗？晚上呢？"
            elif "Steer running" in prompt:
                if "keep signature" in prompt:
                    assert "补充要求" in prompt and "discard this" not in prompt
                    data = {"edits": [], "summary": "Revised edit"} if edit else "Revised answer"
                else:
                    time.sleep(4 if not edit and os.getenv("UI_SMOKE") == "1" else 1.4)
                    data = {"command":{"purpose":"discard this","program":"python3","args":["--version"],"cwd":"."}} if edit else "discard this"
            elif "Waiting FIFO" in prompt:
                time.sleep(.16)
                assert not edit
                data = "Queued reply"
            elif "MCP exercise" in prompt:
                serialized = json.dumps(body, ensure_ascii=False)
                assert "mcp-test-secret" not in serialized and "127.0.0.1" not in serialized
                assert self.headers.get("Authorization") == "Bearer synthetic-model"
                active = edit and "unavailable" not in prompt and "untrusted_result" not in prompt
                assert ("local fixture lookup" in serialized) == active
                data = {"external_tool":{"name":"lookup","arguments":{"query":"tag"}}}
                if "mixed" in prompt:
                    data["edits"] = []
                elif "untrusted_result" in prompt and "repeat" not in prompt:
                    assert "APPROVAL_REQUIRED" in prompt
                    data = {"edits":[],"summary":"Tool output received"}
            elif "Mixed validation errors" in prompt:
                if body["model"] == "another":
                    if "Tool read_file" in prompt:
                        data = {"edits":[{"op":"modify","id":"F1","before":"a = 1","after":"a = 3"}]}
                    else:
                        assert "lines must be an integer" in prompt
                        data = {"tools":[{"tool":"read_file","query":"app/second.py"}]}
                elif "Correction:" in prompt:
                    data = {"tools":[{"tool":"read_file","query":"app/second.py","lines":500}]}
                else:
                    data = "I have changed it."
            elif "Repair after search" in prompt:
                if "Tool read_file" in prompt:
                    if "arguments" in prompt and "Correction:" not in prompt:
                        data = {"tools":[{"tool":"read_file","query":"app/second.py","lines":500}]}
                    else:
                        anchor = "a = 1" if "Correction:" in prompt else "missing"
                        data = {"edits":[{"op":"modify","id":"F1","before":anchor,"after":"a = 4"}]}
                elif "Correction:" in prompt:
                    data = {"tools":[{"tool":"read_file","query":"app/second.py"}]}
                else:
                    data = {"tools":[{"tool":"read_file","query":"app/second.py","lines":500}]}
            elif "Repair two batches" in prompt:
                if "Tool read_file" in prompt:
                    data = "`data/users.py:2`"
                elif "Tool search_files" in prompt:
                    if "Correction:" in prompt:
                        assert "lines must be an integer" in prompt
                        data = {"tools":[{"tool":"read_file","path":"data/users.py","start":"2","lines":"1"}]}
                    else:
                        data = {"tools":[{"tool":"read_file","query":"data/users.py","lines":500}]}
                elif "Correction:" in prompt:
                    data = {"tools":[{"tool":"search_files","query":"users.py"}]}
                else:
                    data = {"tools":[{"tool":"search_files","query":"users.py","bad":True}]}
            elif "Verify first citation" in prompt:
                assert not edit and "present_card" not in prompt
                if "Tool read_file" in prompt:
                    data = "`app/second.py:1`"
                elif "outside the inspected lines" in prompt:
                    data = {"tools": [{"tool": "read_file", "query": "app/second.py"}]}
                else:
                    data = "`app/second.py:999`"
            elif "Mirror package style" in prompt:
                assert edit
                if "Tool read_file" not in prompt:
                    assert "present_card" not in prompt
                    data = {"tools": [{"tool": "read_file", "query": "app/billing/profile.py"}]}
                else:
                    assert "F1 app/billing/profile.py" in prompt and "F2 " not in prompt
                    assert "app/billing/order_profile.py" in prompt and "\n    return present_card(uid)" in prompt
                    assert "OTHER_PACKAGE" not in prompt and prompt.count("present_card") == 1
                    data = {"edits":[{"op":"modify","id":"F1","before":"pass","after":"return present_card(uid)"}]}
            elif "Check history privacy" in prompt:
                assert len(messages) == 4 and messages[-2]["content"] == "Plan B"
                data = "Filtered."
            elif "请核对表格" in prompt:
                assert "| 条件 | 说明 |\n| --- | --- |\n| 不要求梯度 | requires_grad=False |\n| 在 CPU 上 | 先调用 .cpu() |" in prompt
                assert "\ufffc" not in prompt
                data = "表格收到"
            elif "Check memory" in prompt:
                assert any("Always use rule zero." in m["content"] for m in messages[:-1])
                assert messages[-2]["content"] == "Plan B" and messages[-3]["content"] == "Most recent"
                assert body["max_completion_tokens"] == 2048
                data = "Memory verified."
            elif "Six turns" in prompt:
                data = {"tools":[{"tool":"search_files","query":"entry" + str(prompt.count("Tool search_files"))}]}
            elif "Repeat tool" in prompt:
                item = {"tool":"search_files","query":"entry"}
                data = {"tools":[{"query":"entry","tool":"search_files"} if "Tool search_files" in prompt else item]}
            elif prompt.split("\n\n", 1)[0] == "用户要求\nInvalid tool":
                data = {"tools":[{"tool":"run_command","query":"invalid"}]}
            elif "Leaked control" in prompt:
                if "Correction:" in prompt and "repeat" not in prompt:
                    assert "<|open|>" not in prompt and "Tool search_code" not in prompt
                    data = "Recovered"
                else:
                    data = '<|open|>tools<|sep|><|open|>call tool="search_code" index="1"<|sep|>'
            elif "Literal control" in prompt:
                data = "Example: `<|open|>tools<|sep|>`"
            elif "Recover search" in prompt:
                if "Tool read_file" in prompt:
                    data = "`data/users.py:2`"
                elif "Correction:" in prompt:
                    data = {"tools":[{"tool":"read_file","query":"data/users.py","start":2,"lines":1}]}
                else:
                    data = {"tools":[{"tool":"search_code","query":"not-to-be-executed"},
                                     {"tool":"read_file","query":"data/users.py","start":0}]}
            elif "Repair batch then arguments" in prompt:
                if "Tool read_file" in prompt:
                    data = {"edits":[{"op":"modify","id":"F1","before":"return str(user_id)","after":"return repr(user_id)"}]}
                elif "Correction:" not in prompt:
                    data = {"tools":[]}
                elif "start must be an integer" in prompt and "repeat" not in prompt:
                    assert "call 2" in prompt and "discarded-input" not in prompt
                    data = {"tools":[{"tool":"read_file","query":"data/users.py"}]}
                else:
                    data = {"tools":[{"tool":"search_code","query":"discarded-input"},
                                     {"tool":"read_file","query":"data/users.py","start":0}]}
            elif "Repeat invalid batch" in prompt:
                data = {"tools":[]}
            elif "Repeat invalid arguments" in prompt:
                data = {"tools":[{"tool":"read_file","query":"data/users.py","lines":0}]}
            elif "Recover proposal" in prompt:
                if "Tool read_file" not in prompt:
                    data = {"title":"修改用户转换逻辑","tools":[{"tool":"read_file","query":"data/users.py"}]}
                elif "Correction:" not in prompt:
                    data = "I already edited the project."
                else:
                    data = {"edits":[{"op":"modify","id":"F1","before":"return str(user_id)","after":"return repr(user_id)"}]}
            elif "Repair anchor" in prompt or "Repeat bad anchor" in prompt:
                if "Tool read_file" not in prompt:
                    data = {"tools":[{"tool":"read_file","query":"app/second.py"}]}
                elif "Correction:" in prompt and ("Repair anchor" in prompt or
                        "until switch" in prompt and body["model"] == "another"):
                    assert "F1" in prompt.split("Correction:")[-1] and "discarded-text" not in prompt
                    data = {"edits":[{"op":"modify","id":"F1","before":"a = 1","after":"a = 3"}]}
                else:
                    data = {"edits":[{"op":"modify","id":"F1","before":"a  = 1","after":"discarded-text"}]}
            elif "Missing source ID" in prompt:
                if "Tool search_code" not in prompt:
                    data = {"tools":[{"tool":"read_file","query":"app/second.py"},{"tool":"search_code","query":"# stable"}]}
                elif "identify target" in prompt and "F2 data/first.py" not in prompt:
                    note = prompt.rsplit("\n\n", 1)[-1]
                    assert "data/first.py" in note and "app/second.py" not in note and "read_file" in note
                    data = {"tools":[{"tool":"read_file","query":"data/first.py"}]}
                elif "unsafe" in prompt:
                    data = {"edits":[{"op":"modify","id":"F9","before":"a = 1","after":"a = 8"},
                                     {"op":"create","path":"../outside.py","after":"bad"}]}
                elif "F2 data/first.py" in prompt:
                    data = {"edits":[{"op":"modify","id":"F2","before":"a = 1","after":"a = 12"}]}
                elif "Correction:" in prompt:
                    assert "F9" not in prompt and "discarded-text" not in prompt
                    data = {"tools":[{"tool":"read_file","query":"data/first.py"}]}
                else:
                    assert "data/first.py" in prompt
                    data = {"edits":[{"op":"modify","id":"F9","before":"a = 1","after":"discarded-text"}]}
            elif "Repair Python import" in prompt:
                if "Tool search_code" not in prompt:
                    data = {"tools":[{"tool":"search_code","query":"count_items"}]}
                else:
                    before = "def count_items(rows):\n    pass"
                    after = "def count_items(rows):\n    return Counter(rows)"
                    if "Correction:" in prompt:
                        assert "from collections import Counter" in prompt and "Counter" in prompt.split("Correction:")[-1]
                        after = "from collections import Counter\n\n" + after
                    data = {"edits":[{"op":"modify","id":"F1","before":before,"after":after}]}
            elif "Repair Java" in prompt:
                if "Tool search_code" not in prompt:
                    data = {"tools":[{"tool":"search_code","query":"amountDue"}]}
                else:
                    assert "package app;" in prompt and "// end of class" in prompt
                    replacement = "return 2;" if "Correction:" in prompt else 'return "broken";'
                    if "dependency" in prompt:
                        replacement = "return ProjectHelper.read();"
                    if "import" in prompt.split("\n\n", 1)[0]:
                        replacement = "return Comparator.<Integer>naturalOrder().compare(1, 2);"
                        if "Correction:" in prompt:
                            assert "java.util.Comparator" in prompt.split("Correction:")[-1]
                            replacement = replacement.replace("Comparator", "java.util.Comparator")
                    assert "broken" not in prompt
                    data = {"edits":[{"op":"modify","id":"F1","before":"return 1;","after":replacement}]}
            elif "Grow output" in prompt or "Still too long" in prompt:
                assert "discarded-text" not in prompt
                if body["max_completion_tokens"] == 8192 or "Still too long" in prompt:
                    data = "" if "blank" in prompt else '{"edits":[{"before":"discarded-text'
                else:
                    assert body["max_completion_tokens"] == 16384
                    data = {"summary":"Recovered","edits":[]}
            elif "Visible partial" in prompt:
                data = "Already visible"
            elif "Bad proposal" in prompt:
                data = "I already edited the project."
            elif "Malformed search" in prompt:
                if "Correction:" in prompt:
                    data = "Which module?"
                else:
                    data = '{"tools":[{"tool":"list_files"}]'
            elif "Mixed actions" in prompt:
                data = {"tools":[{"tool":"run_command","query":"bad"}],"edits":[]}
            elif "Shared correction" in prompt:
                data = {"tools":[]} if "Correction:" not in prompt else "Done."
            elif "Refuse unsafe" in prompt:
                data = {"edits":[{"op":"create","path":"../outside.py","after":"bad"}]}
            elif "修复刚才采纳" in prompt:
                assert "F1 app/signup_input.py" in prompt and "AssertionError" in prompt
                assert "我的下一条草稿" not in prompt
                data = {"summary": "修复验证问题", "edits":[
                    {"op":"modify", "id":"F1", "before":"return bool(email)", "after":"return '@' in email"}]}
            elif "Workflow malformed" in prompt and "Correction:" in prompt:
                data = {"tools":[{"tool":"impossible","query":"app"}]}
            elif "Workflow terminal" in prompt:
                if "Approved command result" in prompt:
                    assert "Python 3." not in prompt
                    data = {"edits":[], "summary":"Reviewed local status"}
                else:
                    data = {"command":{"purpose":"检查本地工具链","program":"python3","args":["--version"],"cwd":"."}}
            elif "Workflow unsafe" in prompt:
                data = {"command":{"purpose":"unsafe","program":"python3","args":["--version"],"cwd":"../other"}}
            elif "Workflow " in prompt and "F1 app/signup_input.py" not in prompt:
                data = {"tools":[{"tool":"search_code","query":"def register(email):"}]}
            elif "Workflow " in prompt:
                if "tiny copy" not in prompt:
                    assert "Keep signup synchronous" in prompt
                change = "return bool(email)"
                if "Correction:" in prompt:
                    assert "AssertionError" in prompt and "Traceback" not in prompt
                    assert "assertFalse" not in prompt and "return bool" not in prompt
                    change = "return '@' in email" if "repeat" not in prompt else change
                data = {"summary":"Review the registration rule", "edits":[
                    {"op":"modify","id":"F1","before":"return True","after":change}]}
                if "weaken test" in prompt and "Correction:" in prompt:
                    data["edits"].append({"op":"create","path":"app/test_skip.py","after":"pass"})
            elif "Rules allowed" in prompt:
                assert "Prefer a stable checkout implementation" in prompt
                assert "pagination style" not in prompt
                assert "Prefer a stable checkout" not in messages[0]["content"]
                data = "Reviewed"
            elif "Rules disabled" in prompt:
                assert "Prefer a stable checkout" not in prompt and "pagination style" not in prompt
                data = "No rules"
            elif "Normalize batch aliases" in prompt:
                assert "Correction:" not in prompt
                if "Tool list_files" in prompt:
                    assert "Tool find_symbol (UserRepository)" in prompt and "Tool find_references (UserRepository)" in prompt
                    data = "Verified"
                else:
                    data = {"tools":[{"tool":"list_files","directory":"app"},{"tool":"find_symbol","identifier":"UserRepository"},
                                     {"tool":"find_references","identifier":"UserRepository"}]}
            elif "Reject entire batch" in prompt:
                assert "Tool search_code" not in prompt and "data/users.py" not in prompt
                if "Correction:" in prompt:
                    data = "Stopped"
                elif "duplicate" in prompt:
                    data = '{"tools":[{"tool":"search_code","query":"load_user"},{"tool":"read_file","query":"bad","query":"data/users.py"}]}'
                else:
                    path = "data/users.py" if "range" in prompt else ("../outside" if "traversal" in prompt else "data/.env")
                    data = {"tools":[{"tool":"search_code","query":"load_user"},{"tool":"read_file","query":path,"start":999}]}
            elif "Code block only" in prompt:
                data = '```python\n{"tools":[{"tool":"search_code","query":"load_user"}]}\n```'
            elif "Strict proposal title" in prompt:
                data = '# 检查生成配置\n\n{"edits":[],"summary":"Verified"}'
            elif "Fenced proposal" in prompt:
                data = '```json\n  {"edits":[],"summary":"No changes"}\n```'
            elif "Check citation" in prompt or "Code example" in prompt or "Bad link" in prompt:
                if "Tool read_file" not in prompt:
                    if "Check citation" in prompt:
                        assert "search the project before answering" in prompt
                    data = {"tools":[{"tool":"read_file","query":"data/users.py","start":2,"lines":1}]}
                elif "Code example" in prompt:
                    data = '```python\nprint("`fake.py:99`")\n```'
                elif "Bad link" in prompt:
                    data = "[link](data/users.py:999)"
                elif "Correction:" in prompt:
                    data = "`data/users.py:2`"
                else:
                    data = "`data/users.py:3`"
            elif "Update one setting" in prompt or "Update both settings" in prompt:
                both = "Update both settings" in prompt
                if "Tool search_code" not in prompt:
                    assert "This turn request tools only" in prompt
                    data = {"title":"设置修改","tools":[{"tool":"search_code","query":"# stable"}]}
                    if both:
                        data["tools"].append({"tool":"search_code","query":"# unchanged"})
                else:
                    assert "This turn request tools only" not in prompt
                    assert "These tools have already run" in prompt
                    match = re.search(r"(F\d+) app/second.py L1-L4", prompt)
                    assert match and "a = 1" in prompt
                    data = {"edits":[{"op":"modify","id":match[1],"before":"a = 1","after":"a = 3"}]}
                    if both:
                        assert "Tool search_code (# unchanged)" in prompt
                        data["edits"].append({"op":"modify","id":match[1],"before":"b = 2","after":"b = 4"})
            elif "No content billed" in prompt:
                data = ""
            elif "调整两个模块的默认值" in prompt:
                current = ("app/profile.py", "app/ProfileViewModel.kt", "app/Profile.java")
                assert edit and "repo." in prompt and sum(prompt.count("F1 " + path) for path in current) == 1
                if "Tool search_code" not in prompt:
                    data = {"tools":[{"tool":"search_code","query":"# stable"}]}
                elif "Tool read_file" not in prompt:
                    assert "data/first.py" in prompt and "app/second.py" in prompt
                    data = {"tools":[{"tool":"read_file","query":p} for p in ("data/first.py", "app/second.py")]}
                else:
                    ids = [re.search(r"(?m)^(F\d+) " + re.escape(path) + " L1-", prompt)[1]
                           for path in ("data/first.py", "app/second.py")]
                    assert "unsaved" in prompt and set(ids) == {"F2", "F3"} and prompt.count("# unchanged") == 2
                    data = {"summary":"### 调整两个文件中的默认值\n- 更新了 `first.py` 和 `second.py` 的声明。\n- 保留手动编辑和原来的注释。\n```python\na = 1000\nb = 2000\n```", "edits":[
                        {"op":"modify","id":i,"before":"= "+v,"after":"= "+v+"000"}
                        for i in ids for v in ("1","2")]}
            elif "Compare source links" in prompt:
                assert "app/point.py#1 data/point.py#1 Compare source links" in prompt
                assert "F1 app/point.py L1-L1" in prompt and "F2 data/point.py L1-L1" in prompt
                assert "app_value = 1" in prompt and "data_value = 2" in prompt
                data = "# Compare sources\n\nSee `data/point.py:1` and `app/point.py:1`."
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
            if ("Grow output" in prompt and body["max_completion_tokens"] == 8192) or "Still too long" in prompt or "Visible partial" in prompt:
                finish = "length"
            usage = 'data: {"choices":[],"usage":{"prompt_tokens":100,"completion_tokens":20,"prompt_cache_hit_tokens":20}}\n\n'
            if "Repeat tool" in prompt and "Tool search_files" in prompt:
                usage = ""
            answer = (delta(chunks[0], None) + delta(chunks[1], finish) + usage + "data: [DONE]\n\n").encode()
        elif self.path == "/v1/completions" and body["suffix"].startswith("repo ="):
            assert body["prompt"].endswith("def profile(uid: int):\n    ")
            assert "load_user(" not in body["prompt"]
            code = "present_card(uid)" if "#     return present_card(uid)" in body["prompt"] else "pass"
            answer = ("data: " + json.dumps({"choices": [{"text": code, "finish_reason": "stop"}]}) + "\n\n").encode()
            answer += b"data: [DONE]\n\n"
        else:
            assert self.path == "/v1/completions"
            assert "reasoning_effort" not in body and "thinking" not in body
            assert "repo." in body["prompt"] and "suffix" in body
            assert "loadUser(" in body["prompt"] or "load_user(" in body["prompt"]
            assert ("#     return present_card(uid)" in body["prompt"] if "def profile" in body["prompt"]
                    else "presentCard(id)" in body["prompt"])
            assert "OTHER_PACKAGE" not in body["prompt"] and "PRIVATE_FIXTURE" not in body["prompt"]
            expected = {"fixed-limit": 384, "small-limit": 40}.get(body["model"], 64)
            assert body["max_tokens"] == expected, (body["max_tokens"], expected)
            if body["model"] in {"line-accept", "live-first", "late-filter"}:
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.end_headers()
                try:
                    def piece(text, reason=None):
                        data = {"choices": [{"text": text, "finish_reason": reason}]}
                        self.wfile.write(("data: " + json.dumps(data) + "\n\n").encode())
                        self.wfile.flush()
                    piece("loa")
                    piece("d()\r\n    sec")
                    time.sleep(.16 if body["model"] == "line-accept" else .9)
                    piece("ond()\r\n    third()", "content_filter" if body["model"] == "late-filter" else "stop")
                    self.wfile.write(b"data: [DONE]\n\n")
                except (BrokenPipeError, ConnectionResetError):
                    pass
                return
            text, reason = {
                "capped": ("load()\r\n    repo.lo", "length"),
                "capped-line": ("loadUs", "length"),
                "interrupted": ("load()\n    repo.lo", None),
                "filtered": ("load()\n    repo.lo", "content_filter"),
            }.get(body["model"], ("load()", "stop"))
            answer = ("data: " + json.dumps({"choices": [{"text": text, "finish_reason": reason}]}) + "\n\n").encode()
            if reason:
                answer += b"data: [DONE]\n\n"
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        self.wfile.write(answer)


def modules(dest, dependencies=None, test_sources=()):
    (dest / ".idea").mkdir()
    entries = []
    for folder, imports in (dependencies or {"app": ["data"], "data": []}).items():
        file = f"file://$PROJECT_DIR$/{folder}/{folder}.iml"
        entries.append(f'<module fileurl="{file}" filepath="{file[7:]}" />')
        dep = "".join(f'<orderEntry type="module" module-name="{name}" />' for name in imports)
        (dest / folder / f"{folder}.iml").write_text(f"""<module type="JAVA_MODULE" version="4">
          <component name="NewModuleRootManager" inherit-compiler-output="true">
          <content url="file://$MODULE_DIR$"><sourceFolder url="file://$MODULE_DIR$" isTestSource="{str(folder in test_sources).lower()}" /></content>
          <orderEntry type="sourceFolder" forTests="false" />{dep}</component></module>""")
    (dest / ".idea/modules.xml").write_text('<project version="4"><component name="ProjectModuleManager"><modules>'
                                          + "".join(entries) + '</modules></component></project>')


def reference_fixture(dest):
    for name in ("data", "app", "features", "checks"):
        (dest / name / "profile").mkdir(parents=True)
    (dest / "data/profile/Users.kt").write_text(
        'package profile\nenum class Source { CACHE, NETWORK }\nfun loadUser(id: Long): Long = id\n'
        'fun loadUser(name: String): String = name\nfun Long.decorateId(): Long = this\n')
    (dest / "app/profile/View.kt").write_text(
        'package view\nimport profile.loadUser as fetch\nimport profile.decorateId as decorate\n'
        'fun render(id: Long) = fetch(id)\nfun other() = fetch("other")\n'
        'fun display(id: Long?) = id?.decorate()\n// fetch(1L)\nval example = "loadUser(2L)"\n'
        '/** [decorate] */\nfun kotlinDocs() = 1\n')
    (dest / "app/profile/Other.kt").write_text(
        'package unrelated\nfun loadUser(id: Long) = id\nfun decoy() = loadUser(1L)\n')
    (dest / "features/profile/Feed.kt").write_text(
        'package profile\nfun feed() = loadUser(7L)\nval reader: (Long) -> Long = ::loadUser\n')
    (dest / "checks/profile/UsersTest.kt").write_text(
        'package profile\nfun verifyUser() = loadUser(9L)\n')
    (dest / "app/profile/Legacy.java").write_text(
        'package view;\nimport static profile.UsersKt.loadUser;\nclass Legacy {\n'
        '    long user(long id) { return loadUser(id); }\n'
        '    String other() { return loadUser("else"); }\n}\n')
    (dest / "data/profile/Accounts.java").write_text(
        'package profile;\npublic class Accounts {\n'
        '    public static long fetchAccount(long id) { return id; }\n'
        '    public static boolean fetchAccount(boolean flag) { return flag; }\n}\n')
    (dest / "app/profile/AccountView.java").write_text(
        'package view;\nimport profile.Accounts;\nimport static profile.Accounts.fetchAccount;\n'
        'interface Lookup { long get(long id); }\nclass AccountView {\n'
        '    Lookup loader = Accounts::fetchAccount;\n    long showAccount() { return fetchAccount(1L); }\n'
        '    boolean other() { return Accounts.fetchAccount(false); }\n'
        '    /** @see Accounts#fetchAccount(long) */\n    void docs() {}\n}\n')
    (dest / "data/accounts.py").write_text('def load_account(user_id):\n    return user_id\n')
    (dest / "app/account_view.py").write_text(
        'from accounts import load_account as fetch\n'
        'def show_account(user_id):\n    return fetch(user_id)\n'
        'def dynamic(obj):\n    return obj.load_account(7)\n')
    (dest / "app/hidden.py").write_text('from accounts import load_account\nload_account(8)\n')
    (dest / "app/profile/Hidden.kt").write_text('package profile\nfun hidden() = loadUser(8L)\n')
    (dest / "app/.aiignore").write_text('hidden.py\nprofile/Hidden.kt\n')
    modules(dest, {"app": ["data"], "data": [], "features": ["data"], "checks": ["data"]}, ("checks",))


def retrieval_fixture(dest, code):
    for n in range(8):
        package = f"warehouses.region{n}"
        folder = package.replace(".", "/")
        store = dest / "data" / folder
        store.mkdir(parents=True)
        client = store if code == "PY" else dest / "app" / folder
        client.mkdir(parents=True, exist_ok=True)
        if code == "AI":
            (store / "StockPort.kt").write_text(
                f"package {package}\ninterface StockPort {{\n    fun lookupRegion{n}(sku: Long): Long\n}}\n")
            local = f"package {package}\n"
            specific = f"package portal\nimport {package}.StockPort\n"
            use = "fun result(port: StockPort) = port.lo\n"
            ext = "kt"
        elif code == "IU":
            (store / "StockPort.java").write_text(
                f"package {package};\npublic interface StockPort {{\n    long lookupRegion{n}(long sku);\n}}\n")
            local = f"package {package};\n"
            specific = f"package portal;\nimport {package}.StockPort;\n"
            use = f"class View{n} {{ long result(StockPort port) {{ return port.lo; }} }}\n"
            ext = "java"
        else:
            (store / "stock_port.py").write_text(
                f"class StockPort:\n    def lookup_region_{n}(self, sku):\n        return sku\n")
            local = "from stock_port import StockPort\n"
            specific = f"from {package}.stock_port import StockPort\n"
            use = "port = StockPort()\nport.lo\n"
            ext = "py"
        (client / f"Local.{ext}").write_text(local + use)
        (dest / "app" / f"Import{n}.{ext}").write_text(specific + use)


def fixture(root, code):
    suffix = {"AI": "android", "IU": "idea", "PY": "pycharm"}[code]
    dest = root / "sample"
    shutil.copytree(project / "fixtures" / suffix, dest)
    if code != "PY":
        for path in ("app/profile.py", "data/users.py"):
            text = (project / "fixtures/pycharm" / path).read_text()
            (dest / path).write_text(text.replace("<caret>", ""))
    (dest / "app/point.py").write_text("app_value = 1\n")
    (dest / "data/point.py").write_text("data_value = 2\n")
    for name in ("data/first.py", "app/second.py"):
        (dest / name).write_text("a = 1\n# stable\n# unchanged\nb = 2\n")
    for name in ("old", "obsolete", "moving", "caller"):
        (dest / f"data/{name}.py").write_text("from data.old import hello\n" if name == "caller" else "def hello(): return 1\n")
    (dest / "app/Calls.kt").write_text("import data.nextPage\nfun nextPageSize() = 2\nfun advance() = nextPage(1, 2)\n"
                                       "fun size() = nextPageSize()\nfun verify() { if (nextPage(1, 2) == 3) {\n} }\n")
    (dest / "app/blocked").mkdir()
    (dest / "app/blocked/moving.py").write_text("# occupied")
    (dest / "data/.env").write_text("# stable PRIVATE_FIXTURE")
    (dest / "app/Amount.java").write_text("package app;\npublic class Amount {\n"
                                         "    int amountDue() {\n" + "\n" * 6 + "        return 1;\n    }\n} // end of class\n")
    (dest / "app/order_profile.py").write_text("def order_profile(uid: int):\n    return present_card(uid)\n")
    (dest / "app/OrderProfile.java").write_text("package app;\nclass OrderProfile {\n"
        "    String orderProfile(long id) {\n        return presentCard(id);\n    }\n}\n")
    (dest / "app/OrderProfileViewModel.kt").write_text("package app\nclass OrderProfileViewModel {\n"
        "    fun orderProfile(id: Long) = presentCard(id)\n}\n")
    (dest / "app/AProfileViewModel.kt").write_text("package wrong\nfun profile() = OTHER_PACKAGE()\n")
    (dest / "app/AProfile.java").write_text("package wrong;\nclass AProfile {\n    String profile() { return OTHER_PACKAGE(); }\n}\n")
    billing = dest / "app/billing"
    billing.mkdir()
    (billing / "profile.py").write_text("def profile(uid: int):\n    pass\n")
    (billing / "order_profile.py").write_text("def order_profile(uid: int):\n    return present_card(uid)\n")
    (billing / "a_profile.py").write_text("def profile(uid):\n    return PRIVATE_FIXTURE\n")
    (billing / ".aiignore").write_text("a_profile.py\n")
    tally = dest / "app/tally"
    tally.mkdir()
    (tally / "count_items.py").write_text("def count_items(rows):\n    pass\n")
    (tally / "count_orders.py").write_text("from collections import Counter\n\ndef count_orders(rows):\n    return Counter(rows)\n")
    (dest / "app/dispatchJob.kt").write_text(
        "package app\n// fun dispatchJob()\nval hint = \"dispatchJob()\"\n"
        "/*\n dispatchJob()\n*/\nfun dispatchJob() { dispatchJob() }\n"
        + "".join(f"fun job{i}() = dispatchJob()\n" for i in range(5))
        + "fun nested() = listOf(" + "1, " * 90 + "dispatchJob())\n")
    folder = dest / "app/many"
    folder.mkdir()
    for i in range(205):
        (folder / f"lateTarget{i}.py").write_text("x = 1\n")
    (folder / "tail.py").write_text("def lateTarget(): pass\n")
    (dest / "app/AGENTS.md").write_text("Prefer a stable checkout implementation.\n")
    (dest / "data/AGENTS.md").write_text("Use the catalog's pagination style.\n")
    (dest / "app/blocked/.aiignore").write_text("AGENTS.md\n")
    (dest / "app/blocked/AGENTS.md").write_text("PRIVATE_FIXTURE")
    (dest / "data/Names.kt").write_text("package names\nfun tagFor(id: Int) = id.toString()\n")
    (dest / "app/Names.kt").write_text(
        'import names.tagFor as tag\nval plain = "tagFor(4)"\nval msg = "id: ${tag(1)}"\n'
        'val multiline = """\n${names.tagFor(2)}\n"""\nval unrelated = "\\${tag(3)}"\n')
    (dest / "data/Toll.kt").write_text("package shop.pay\nfun payToll() = 1\n")
    (dest / "app/OtherToll.kt").write_text("package bikes\nfun payToll() = 2\nfun testCheckout() = payToll()\n")
    (dest / "app/TollTest.kt").write_text("import shop.pay.payToll as bill\nfun testPrice() = bill()\nfun unrelated() = x.bill()\n")
    (dest / "data/Tariff.java").write_text("package billing;\npublic class Tariff {\n  public static int sumFare(int x) { return x + 1; }\n}\n")
    (dest / "app/FareTest.java").write_text(
        "import billing.Tariff;\nclass FareTest {\n  java.util.function.IntUnaryOperator fare = Tariff::sumFare;\n"
        "  int foo() { return Tariff.sumFare(2); }\n}\n")
    (dest / "data/costs.py").write_text("def item_cost():\n    return 1\n")
    (dest / "data/check_costs.py").write_text("from .costs import item_cost as total\ndef price():\n    return total()\n")
    (dest / "app/cost_tests.py").write_text("import data.costs as calc\nassert calc.item_cost()\nother.item_cost()\n")
    (dest / "app/notify.py").write_text("notify()\n" * 15)
    (dest / "app/submit.py").write_text("def submit():\n    notify()\n")
    (dest / "data/labels.py").write_text('"""def label_for(): ...\nlabel_for()"""\ndef label_for():\n    return 1\n')
    (dest / "app/labels.py").write_text(
        "from data.labels import label_for as make_label\n"
        "# make_label()\nexample = 'label_for()'\n"
        "def show():\n    return make_label(), make_label()\n"
        "other.make_label()\n")
    (dest / "app/Other.kt").write_text("import data.nextPage as advanceTo\nfun use() = advanceTo(1, 2)\n")
    (dest / "app/noise.py").write_text("make_label()\nadvanceTo(2)\n")
    (dest / "app/signup_input.py").write_text("def register(email):\n    return True\n")
    (dest / "app/test_registration.py").write_text(
        "import unittest\nfrom signup_input import register\nclass Email(unittest.TestCase):\n"
        "    def test_email(self):\n        self.assertFalse(register('bad'))\n"
        "        self.assertTrue(register('a@example.org'))\n")
    reference_fixture(dest)
    retrieval_fixture(dest, code)
    if os.getenv("PREDICTION_REPLAY") == "1":
        sys.path.insert(0, str(project / "tests/eval"))
        import next_edit_replay
        next_edit_replay.prepare(dest, code)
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


def ide_command(home, product, root, report, starter, props, ui=False):
    launch = product["launch"][0]
    paths = ["config", "system", "plugins", "log"]
    for name in paths:
        (root / name).mkdir(exist_ok=True)
    cp = os.pathsep.join(str(home / "lib" / jar) for jar in launch["bootClassPathJarNames"])
    options = (home / "Resources" / launch["vmOptionsFilePath"]).read_text().splitlines()
    cmd = [str(home / "jbr/Contents/Home/bin/java")]
    cmd += [line for line in options if line.startswith("-") and not line.startswith("-Xmx")]
    cmd += [line.replace("$APP_PACKAGE", str(home.parent)) for line in launch["additionalJvmArguments"]]
    cmd += [f"-Didea.{name}.path={root/name}" for name in paths]
    cmd += props
    headless = "false" if ui else "true"
    cmd += ["-Xmx1600m", f"-Djava.awt.headless={headless}", f"-Didea.is.headless={headless}", "-Dsplash=false",
            "-Didea.no.platform.update=true", "-Didea.initially.ask.config=false", "-Didea.disable.statistics=true",
            f"-Didea.home.path={home}", f"-Dsandbox.report={report}", "-cp", cp, launch["mainClass"], starter]
    return cmd


def run(home):
    product = json.loads((home / "Resources/product-info.json").read_text())
    code = product["productCode"]
    root = Path(tempfile.mkdtemp(prefix=code + "-", dir=project / "build/smoke"))
    print("Testing", product["name"], root, flush=True)
    lib = root / "plugins/Assistant/lib"
    lib.mkdir(parents=True)
    shutil.copy(dist, lib)
    runner = root / "plugins/SandboxTests/lib"
    runner.mkdir(parents=True)
    shutil.copy(dist.with_name("test.jar"), runner)
    report = root / "result.txt"
    migration = os.getenv("MIGRATION_FROM")
    props = []
    env = None
    options = root / "config/options"
    options.mkdir(parents=True)
    (options / "security.xml").write_text('<application><component name="PasswordSafe">'
                                          '<option name="PROVIDER" value="MEMORY_ONLY"/></component></application>')
    if migration:
        (root / "home").mkdir()
        (root / "tmp").mkdir()
        env = {"HOME": str(root / "home"), "TMPDIR": str(root / "tmp"),
               "PATH": "/usr/bin:/bin:/usr/sbin:/sbin", "LANG": "en_US.UTF-8"}
        props += [f"-Duser.home={root/'home'}", f"-Djava.io.tmpdir={root/'tmp'}"]
    if migration and migration != "seed":
        previous = Path(migration).resolve(strict=True)
        if previous.parent != root.parent or not (previous / "result.txt").read_text().endswith("OK\n"):
            raise ValueError("Use a successful isolated migration profile")
        for item in ("settings.xml", "history.json", "credential-ids.txt", "policy.xml"):
            shutil.copy(previous / item, root)
        with ZipFile(previous / "plugins/Assistant/lib/assistant.jar") as jar:
            version = ElementTree.fromstring(jar.read("META-INF/plugin.xml")).findtext("version")
        props.append(f"-Dsandbox.previous={version}")
        source = previous / "config/options"
        for item in ("Assistant.xml", "project.default.xml"):
            shutil.copy(source / item, options)
        for item in ("CodeTwillPredictionUsage.xml", "CodeTwillPreferences.xml"):
            if (source / item).exists():
                shutil.copy(source / item, options)
    if not migration and os.environ.get("BASIC_ONLY") != "1":
        props = fixture(root, code)
    if not migration and code == "AI" and os.getenv("GRADLE_SMOKE") == "1":
        wrapper = (project / "gradle/wrapper/gradle-wrapper.properties").read_text().splitlines()
        url = next(v.split("=", 1)[1] for v in wrapper if v.startswith("distributionUrl=")).replace("\\:", ":")
        props.append(f"-Dsandbox.gradle.url={url}")
    ui = not migration and os.getenv("UI_SMOKE") == "1"
    if not ui:
        # Headless Metal uses a bold label font, masking the difference between plain and rich paste.
        props.append("-Dswing.boldMetal=false")
    cmd = ide_command(home, product, root, report, "assistantSmoke", props, ui)
    timeout = 240 if ui else 140
    if os.getenv("GRADLE_SMOKE") == "1":
        timeout = 510
    try:
        with (root / "startup.log").open("w") as log:
            rc = subprocess.run(cmd, stdout=log, stderr=subprocess.STDOUT, timeout=timeout, cwd=root, env=env).returncode
    except subprocess.TimeoutExpired:
        rc = -1
    result = report.read_text() if report.exists() else ""
    failed = rc or not result.endswith("OK\n")
    if result:
        print(result[-3800:] if failed else result[:3800], flush=True)
    if failed:
        print((root / "startup.log").read_text(errors="replace")[-1250:], flush=True)
        return False
    shutil.rmtree(root / "system", ignore_errors=True)
    return True


if __name__ == "__main__":
    dist = Path(os.environ["CODETWILL_TEST_JAR"])
    if os.getenv("MIGRATION_FROM"):
        sys.exit(0 if sys.argv[1:] and all(run(Path(h).absolute()) for h in sys.argv[1:]) else 1)
    with ThreadingHTTPServer(("127.0.0.1", 0), Model) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        from concurrent.futures import ThreadPoolExecutor
        # Do not compete for window focus or time input during another IDE startup.
        with ThreadPoolExecutor(max_workers=1 if os.getenv("UI_SMOKE") == "1" else 2) as workers:
            results = list(workers.map(run, [Path(h).absolute() for h in sys.argv[1:]]))
        server.shutdown()
    sys.exit(0 if results and all(results) else 1)
