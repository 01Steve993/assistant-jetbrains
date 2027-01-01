"""Post-IDE routing checks. Live proposals never share a process with other proposals or controls."""
import ast
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile

import routing_suite as suite
from context_checks import isolated
from java_checks import jdk_home, launch


def replay(task, faulty=False):
    oracle = suite.oracles[task["id"]]
    if task["mode"] == "ask":
        return oracle["fault" if faulty else "answer"]
    return [dict(edit) for edit in (oracle["bad"] if faulty else task["edits"])]


def _answer(task, answer):
    oracle = suite.oracles[task["id"]]
    if not isinstance(answer, str) or not answer.strip() or len(answer) > 32000:
        return "missing_answer", {}
    text = answer.strip()
    if task["group"] == "recovery":
        topics = [bool(re.search(pattern, text, re.I)) for pattern in oracle["topics"]]
        question = (text.endswith(("?", "？")) and text.count("?") + text.count("？") == 1
                    and not re.search(r"已(?:经)?(?:修|改|更|处理|完成)|我会|我将|默认采用|```", text))
        return (None if question and all(topics) else "missing_clarification"), dict(question=question, topics=topics)
    seen = re.findall(r"`([\w./-]+:\d+)`", text)
    cited = sorted(seen) == sorted(task["citations"])
    if not cited:
        return "wrong_citations", dict(citations=False)
    rest = re.sub(r"`[\w./-]+:\d+`", "", text).strip()
    if task["group"] == "retrieval":
        valid = bool(re.fullmatch(r"[\s,，、和*-]*", rest))
        return (None if valid else "wrong_citations"), dict(citations=valid)
    try:
        values = json.loads(rest.strip("`").removeprefix("json").strip())
        expected = json.loads(oracle["answer"].split(" `", 1)[0])
        valid = values == expected and all(type(v) is type(w) for v, w in zip(values, expected))
    except (ValueError, RecursionError):
        return "answer_format", dict(citations=True, array=False)
    if not isinstance(values, list):
        return "answer_format", dict(citations=True, array=False)
    return (None if valid else "wrong_answer"), dict(citations=True, array=True, values=valid)


def _conventions(task, files):
    oracle = suite.oracles[task["id"]]
    rules = oracle["rules"]
    missed = [rule for path, code in files.items() if rules and path.startswith("app/")
              for rule in _missed(task["language"], code, rules)]
    for path in task.get("clientPaths", ()):
        symbol, code = re.escape(task["symbol"]), files[path]
        if task["language"] == "python":
            call = rf"\bcall_{symbol}\b"
        else:
            alias = re.search(rf"(?m)^\s*import\s+[\w.]+\.{symbol}\s+as\s+(\w+)", code)
            name = f"(?:{symbol}|{alias.group(1)})" if alias else symbol
            call = rf"(?:\b{name}\s*\(|::\s*{name}\b)"
        missed.extend(_missed(task["language"], code, [("delegate", call)]))
    if "adapter" in oracle:
        path, pattern = oracle["adapter"]
        missed.extend(_missed(task["language"], files[path], [("adapter", pattern)]))
    return missed


def _missed(language, code, rules):
    if language == "python":
        try:
            tree = ast.parse(code)
        except (SyntaxError, ValueError, RecursionError):
            return ["python_syntax"]
        # Comments and string contents cannot impersonate a call or a specific construct.
        aliases = {node.asname: node.name for node in ast.walk(tree) if isinstance(node, ast.alias) and node.asname}
        tokens = []
        for node in ast.walk(tree):
            tokens.append(type(node).__name__)
            if isinstance(node, ast.Name):
                tokens.append(node.id)
            if isinstance(node, ast.Attribute):
                tokens.append(node.attr)
            if isinstance(node, ast.Call) and isinstance(node.func, ast.Name):
                tokens.append("call_" + aliases.get(node.func.id, node.func.id))
            if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute):
                tokens.append("call_" + node.func.attr)
        code = " ".join(tokens)
    else:
        code = re.sub(r'//[^\n]*|/\*.*?\*/|""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'', " ", code, flags=re.S)
    return [name for name, pattern in rules if not re.search(pattern, code)]


def _verify_source(language, batch, token):
    # A failed equality emits the case index. A crash, timeout, truncated pipe, or early exit
    # cannot establish a successful batch (including one expected to have all assertions fail).
    if language == "python":
        lines = ["import sys", "sys.path.insert(0, '.')",
                 "def eq(a, b):", "    assert type(a) is type(b) and a == b"]
        for i, (key, files) in enumerate(batch):
            lines.extend("import " + path[:-3].replace("/", ".") for path in files)
            tests = suite.oracles[key]["tests"] or "pass"
            lines.extend(["try:", "    " + tests.replace("\n", "\n    "), "except AssertionError:",
                          f"    print('{i},', end='')"])
        return "\n".join(lines + [f"print('{token}', end='')"])
    java = language == "java"
    source = ("""class Verify {
    static void eq(Object a, Object b) { if (!java.util.Objects.deepEquals(a, b)) throw new AssertionError(); }
    public static void main(String[] args) {
""" if java else """fun eq(a: Any?, b: Any?) { if (a != b) throw AssertionError() }
fun main() {
""")
    for i, (key, _) in enumerate(batch):
        source += "try {\n" + suite.oracles[key]["tests"] + "\n}"
        source += (f' catch (AssertionError e) {{ System.out.print("{i},"); }}\n' if java
                   else f' catch (e: AssertionError) {{ print("{i},") }}\n')
    return source + (f'System.out.print("{token}");\n}}}}' if java else f'print("{token}")\n}}')


def _run(language, batch, root):
    home = jdk_home()
    paths = []
    for _, files in batch:
        for name, code in files.items():
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(code, encoding="utf-8")
            paths.append(name)
    token = secrets.token_hex(16)
    verify = _verify_source(language, batch, token)
    options = ["-XX:-UsePerfData", "-XX:ActiveProcessorCount=2", "-XX:+DisableAttachMechanism"]
    if language == "java":
        (root / "Verify.java").write_text(verify, encoding="utf-8")
        args = ["-J" + v for v in options] + ["-J-Xmx256m", "-proc:none", "-encoding", "UTF-8", "-d", ".", *paths, "Verify.java"]
        if launch(root, "javac", args):
            return "compile_error", set()
        run = ["-cp", ".", "Verify"]
    elif language == "kotlin":
        compiler = Path(os.environ.get("KOTLINC", home.parents[2] / "plugins/Kotlin/kotlinc/bin/kotlinc"))
        lib = compiler.resolve().parents[1] / "lib"
        shutil.copyfile(lib / "kotlin-stdlib.jar", root / "stdlib.jar")
        (root / "Verify.kt").write_text(verify, encoding="utf-8")
        args = [*options, "-Xmx512m", f"-Djava.io.tmpdir={root}", f"-Duser.home={root}", "-cp", str(lib / "*"),
                "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-classpath", "stdlib.jar",
                "-d", ".", *paths, "Verify.kt"]
        if isolated(root, home / "bin/java", lib.parent, args, subprocess.DEVNULL, compile_kt=True):
            return "compile_error", set()
        run = ["-cp", ".:stdlib.jar", "VerifyKt"]
    reader, writer = os.pipe()
    with os.fdopen(reader, "rb") as output:
        with os.fdopen(writer, "wb") as sink:
            if language == "python":
                prefix = Path(sys.base_prefix).resolve()
                framework = prefix / "Resources/Python.app/Contents/MacOS/Python"
                python = framework if framework.is_file() else Path(sys.executable).resolve()
                status = isolated(root, python, prefix, ["-IBS", "-c", verify], sink)
            else:
                status = launch(root, "java", [*options, "-Xmx128m", *run], sink)
        raw = output.read()
    if status or not raw.endswith(token.encode()):
        return "test_failure", set()
    markers = raw[:-len(token)].split(b",")
    allowed = {str(i).encode() for i in range(len(batch))}
    if markers[-1] or not set(markers[:-1]) <= allowed:
        return "test_failure", set()
    return None, {batch[int(index)][0] for index in markers[:-1]}


def _behavior(language, batch):
    try:
        with tempfile.TemporaryDirectory() as folder:
            return _run(language, batch, Path(folder).resolve())
    except subprocess.TimeoutExpired:
        return "timeout", set()


def _valid_files(task, files):
    # Derive the exact write set from the trusted operation list, including both ends of a move.
    required = {}
    for edit in task["edits"]:
        required[edit["path"]] = edit["op"] in ("delete", "move", "rename")
        if "destination" in edit:
            required[edit["destination"]] = False
    return (isinstance(files, dict) and files.keys() == required.keys()
            and all(files[path] is None if removed else isinstance(files[path], str)
                    for path, removed in required.items()))


def _project(task, files):
    project = {name: suite.sources[name] for name in task["sources"]}
    project.update(files)
    return {name: code for name, code in project.items() if code is not None}


def _apply(edits):
    files = {}
    for edit in edits:
        path, op = edit["path"], edit["op"]
        if op == "create":
            files[path] = edit["after"]
        elif op == "modify":
            files[path] = files.get(path, suite.sources[path]).replace(edit["before"], edit["after"])
        else:
            if op in ("move", "rename"):
                files[edit["destination"]] = files.get(path, suite.sources[path])
            files[path] = None
    return files


def grade(key, files, answer):
    task = suite.cases[key]
    if not _valid_files(task, files):
        return "wrong_files", {}
    if task["mode"] == "ask":
        return _answer(task, answer)
    failure, failed = _behavior(task["language"], [(key, _project(task, files))])
    if failed:
        failure = "test_failure"
    missed = _conventions(task, files)
    reason = failure or (task["group"] + "_mismatch" if missed else None)
    return reason, dict(behavior=failure is None, missed=missed)


def preflight(tasks):
    """Compile the trusted controls in batches, at most two compiles per JVM language."""
    for faulty in (False, True):
        batches = {}
        for task in tasks:
            key = task["id"]
            proposal = replay(task, faulty)
            if task["mode"] == "ask":
                if (grade(key, {}, proposal)[0] is None) == faulty:
                    raise RuntimeError(f"{key} 回答正反例自检失败")
                if faulty:
                    continue
                files = {}
            else:
                files = _apply(proposal)
                if not _valid_files(task, files) or (not faulty and _conventions(task, files)):
                    raise RuntimeError(f"{key} 参考修改自检失败")
            batches.setdefault(task["language"], []).append((key, _project(task, files)))
        for lang, batch in batches.items():
            failure, failed = _behavior(lang, batch)
            unexpected = failed ^ ({k for k, _ in batch} if faulty else set())
            if failure or unexpected:
                raise RuntimeError(f"{lang} {'错误' if faulty else '正确'}样本隔离验收失败，尚未请求模型。"
                                   f"{failure or sorted(unexpected)}")
