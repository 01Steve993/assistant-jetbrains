"""Separate executable behavior checks and explicit, locally observable style conventions."""
import ast
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile

import context_suite as suite
from java_checks import jdk_home, launch, sandbox


def conventions(key, code):
    if key.startswith("py-"):
        try:
            tree = ast.parse(code)
        except (SyntaxError, ValueError):
            return ["python_syntax"]
        nodes = list(ast.walk(tree))
        names = {node.id for node in nodes if isinstance(node, ast.Name)}
        calls = {node.func.id for node in nodes if isinstance(node, ast.Call) and isinstance(node.func, ast.Name)}
        if key == "py-slug":
            rules = {"slug_local": "slug" in names, "f_string": any(isinstance(n, ast.JoinedStr) for n in nodes)}
        elif key == "py-totals":
            rules = {"defaultdict": "defaultdict" in calls, "dict_result": "dict" in calls,
                     "increment": any(isinstance(n, ast.AugAssign) for n in nodes)}
        else:
            rules = {"next_generator": any(isinstance(n, ast.Call) and isinstance(n.func, ast.Name) and
                     n.func.id == "next" and n.args and isinstance(n.args[0], ast.GeneratorExp) for n in nodes)}
    else:
        # Ignore comments and literals when recognizing target methods and call chains.
        code = re.sub(r'//[^\n]*|/\*.*?\*/|"(?:\\.|[^"\\])*"', ' ', code, flags=re.S)
        patterns = {
            "java-clean": {"final_cleaned": r"\bfinal\s+String\s+cleaned\s*=",
                           "braced_guard": r"if\s*\(\s*cleaned\.isEmpty\(\)\s*\)\s*\{"},
            "java-format": {"root_format": r"\breturn\s+String\.format\(\s*(?:java\.util\.)?Locale\.ROOT\s*,"},
            "java-time": {"final_safe": r"\bfinal\s+long\s+safe\s*=",
                          "time_unit": r"\bTimeUnit\.MINUTES\.toSeconds\(\s*safe\s*\)"},
            "kt-fallback": {"expression": r":\s*String\s*=\s*raw\b",
                            "fallback_chain": r"\.orEmpty\(\)\s*\.trim\(\)\s*\.ifBlank\s*\{"},
            "kt-pipeline": {"sequence": r"entries\.asSequence\(\)", "method_ref": r"\.map\(\s*String::trim\s*\)",
                            "chain_layout": r"\n[ \t]+\.filter\("},
        }
        rules = {rule: re.search(pattern, code) for rule, pattern in patterns[key].items()}
    return [name for name, matched in rules.items() if not matched]


def isolated(root, binary, runtime, args, stdout, compile_kt=False):
    # Only the compiler needs write access. The runtime receives no IDE or provider environment.
    jdk = jdk_home()
    parents = set(root.parents) | set(runtime.parents) | set(jdk.parents)
    if any('"' in str(p) or '\\' in str(p) for p in parents):
        raise RuntimeError("不支持的沙箱路径")
    ancestors = " ".join(f'(literal "{p}")' for p in sorted(parents))
    profile = f"""
(version 1)
(deny default)
(allow process-exec (literal (param "PROGRAM")))
(allow sysctl-read)
(allow file-read* {ancestors} (subpath (param "RUNTIME")) (subpath (param "TMP"))
    (subpath "/System") (subpath "/usr/lib") (subpath "/usr/share")
    (literal "/private/etc/localtime") (literal "/dev/null") (literal "/dev/random") (literal "/dev/urandom"))
(allow file-write* (literal "/dev/null"))
"""
    if compile_kt:
        profile += '(allow file-read* (subpath (param "JDK")))(allow file-write* (subpath (param "TMP")))'
    cmd = [sandbox, "-D", f"PROGRAM={binary}", "-D", f"TMP={root}", "-D", f"RUNTIME={runtime}",
           "-D", f"JDK={jdk}", "-p", profile, binary, *args]
    return subprocess.run(cmd, cwd=root, stdin=subprocess.DEVNULL, stdout=stdout, stderr=subprocess.DEVNULL,
                          timeout=25 if compile_kt else 5, env={"HOME": str(root), "TMPDIR": str(root)}).returncode


def behavior(key, name, code):
    tests = suite.checks[key]
    token = secrets.token_hex(16)
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory).resolve()
        file = root / Path(name).name
        file.write_text(code, encoding="utf-8")
        options = ["-XX:-UsePerfData", "-Xmx128m", "-XX:ActiveProcessorCount=2", "-XX:+DisableAttachMechanism"]
        if file.suffix == ".java":
            (root / "Verify.java").write_text(
                "class Verify { static void eq(Object a,Object b) { if(!java.util.Objects.equals(a,b)) throw new AssertionError(); }"
                " public static void main(String[] args) {\n" + tests + f'\nSystem.out.print("{token}");\n}}}}')
            args = ["-J"+v for v in options] + ["-proc:none", "-encoding", "UTF-8", "-d", ".", file.name, "Verify.java"]
            if launch(root, "javac", args):
                return "compile_error"
            run = ["-cp", ".", "Verify"]
        elif file.suffix == ".kt":
            home = jdk_home()
            compiler = Path(os.environ.get("KOTLINC", home.parents[2] / "plugins/Kotlin/kotlinc/bin/kotlinc"))
            lib = compiler.resolve().parents[1] / "lib"
            shutil.copyfile(lib / "kotlin-stdlib.jar", root / "stdlib.jar")
            (root / "Verify.kt").write_text("fun main() {\n" + tests + f'\nprint("{token}")\n}}')
            args = ["-Xmx512m", "-XX:ActiveProcessorCount=2", "-XX:-UsePerfData", "-XX:+DisableAttachMechanism",
                    f"-Djava.io.tmpdir={root}", f"-Duser.home={root}", "-cp", str(lib / "*"),
                    "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-classpath", "stdlib.jar",
                    "-d", ".", file.name, "Verify.kt"]
            if isolated(root, home / "bin/java", lib.parent, args, subprocess.DEVNULL, compile_kt=True):
                return "compile_error"
            run = ["-cp", ".:stdlib.jar", "VerifyKt"]
        # Only a completed hidden test can print the per-run sentinel. Bound stdout by pipe capacity.
        reader, writer = os.pipe()
        with os.fdopen(reader, "rb") as output:
            with os.fdopen(writer, "wb") as sink:
                if file.suffix == ".py":
                    # macOS framework launchers spawn a second process, which the sandbox disallows.
                    prefix = Path(sys.base_prefix).resolve()
                    framework = prefix / "Resources/Python.app/Contents/MacOS/Python"
                    python = framework if framework.is_file() else Path(sys.executable).resolve()
                    script = f'exec(open("{file.name}", encoding="utf-8").read())\n' + tests + f'\nprint("{token}",end="")'
                    status = isolated(root, python, prefix, ["-IBS", "-c", script], sink)
                else:
                    status = launch(root, "java", options + run, sink)
            if status or not output.read().endswith(token.encode()):
                return "test_failure"
    return None


def grade(key, candidate):
    path, = suite.cases[key]["sources"]
    if set(candidate) != {path} or not isinstance(candidate[path], str):
        return "wrong_files", {}
    try:
        failure = behavior(key, path, candidate[path])
    except subprocess.TimeoutExpired:
        failure = "timeout"
    missed = conventions(key, candidate[path])
    return failure or ("style_mismatch" if missed else None), dict(behavior=failure is None, missed=missed)


def preflight(tasks):
    checked = set()
    for task in tasks:
        if not task["edits"]:
            continue
        edit, = task["edits"]
        name = edit["path"]
        suffix = Path(name).suffix
        if suffix in checked:
            continue
        good = suite.sources[name].replace(edit["before"], edit["after"])
        if grade(task["id"], {name: good})[0] is not None:
            raise RuntimeError(f"{suffix} 隔离验收自检失败，尚未请求模型。")
        checked.add(suffix)
