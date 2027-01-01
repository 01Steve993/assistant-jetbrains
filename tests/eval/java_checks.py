"""Compile one synthetic change and run its hidden unit tests outside the IDE."""
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile

import engineering

sandbox = Path("/usr/bin/sandbox-exec")


def preflight():
    task = engineering.cases["billing-anchor"]
    edit, = task["edits"]
    path = edit["path"]
    good = engineering.sources[path].replace(edit["before"], edit["after"])
    if check_candidate(task["id"], {path: good}) is not None:
        raise RuntimeError("隔离编译或运行检查失败，尚未请求模型。")


def jdk_home():
    home = Path(os.environ.get("JAVA_HOME", "")).resolve()
    if sys.platform != "darwin" or not sandbox.is_file() or not all((home / "bin" / p).is_file() for p in ("javac", "java")):
        raise RuntimeError("工程评测需要 macOS sandbox-exec 和本机 JDK，禁止在未隔离的环境执行提案。")
    return home


def launch(root, tool, args, stdout=subprocess.DEVNULL):
    home = jdk_home()
    binary = home / "bin" / tool
    # Java canonicalizes parent directories. Allow their exact paths, never their subtrees.
    parents = " ".join(f'(literal "{p}")' for p in set(home.parents) | set(root.parents))
    if '"' in str(root) + str(home) or '\\' in str(root) + str(home):
        raise RuntimeError("JDK 或临时目录路径含不支持的字符")
    profile = f"""
(version 1)
(deny default)
(allow process-exec (literal (param "PROGRAM")))
(allow sysctl-read)
(allow file-read* {parents} (subpath (param "JDK")) (subpath (param "TMP"))
    (subpath "/System") (subpath "/usr/lib") (subpath "/usr/share")
    (literal "/private/etc/localtime") (literal "/dev/null") (literal "/dev/random") (literal "/dev/urandom"))
(allow file-write* (literal "/dev/null"))
"""
    if tool == "javac":
        profile += '(allow file-write* (subpath (param "TMP")))'
    command = [sandbox, "-D", f"PROGRAM={binary}", "-D", f"JDK={home}", "-D", f"TMP={root}",
               "-p", profile, binary, *args]
    return subprocess.run(command, cwd=root, stdin=subprocess.DEVNULL, stdout=stdout,
                          stderr=subprocess.DEVNULL, env={"HOME": str(root), "TMPDIR": str(root)}, timeout=8).returncode


def check_candidate(key, candidate):
    paths = engineering.cases[key]["sources"]
    if set(candidate) != set(paths):
        return "wrong_files"
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder).resolve()
        for name in paths:
            path = root / name
            path.parent.mkdir(exist_ok=True)
            path.write_text(candidate[name], encoding="utf-8")
        # A candidate that exits normally before the assertions finish must not pass.
        passed = secrets.token_hex(16)
        (root / "Verify.java").write_text("""
import java.time.*;
import java.util.*;
public final class Verify {
    static void eq(Object actual, Object expected) {
        if (!Objects.deepEquals(actual, expected)) throw new AssertionError();
    }
    static void removed(Class<?> type, String method) {
        for (var m : type.getDeclaredMethods()) if (m.getName().equals(method)) throw new AssertionError();
    }
    public static void main(String[] args) {
""" + engineering.checks[key] + f'\nSystem.out.print("{passed}");\n}}\n}}\n', encoding="utf-8")
        options = ["-XX:-UsePerfData", "-Xmx128m", "-XX:ActiveProcessorCount=2", "-XX:+DisableAttachMechanism"]
        try:
            compile_args = ["-J" + v for v in options] + ["-proc:none", "-encoding", "UTF-8", "-d", ".", *paths, "Verify.java"]
            if launch(root, "javac", compile_args):
                return "compile_error"
            # Bound output by the pipe capacity, even for a runaway print loop.
            reader, writer = os.pipe()
            with os.fdopen(reader, "rb") as output:
                with os.fdopen(writer, "wb") as sink:
                    status = launch(root, "java", [*options, "-cp", str(root), "Verify"], sink)
                if status or not output.read().endswith(passed.encode()):
                    return "test_failure"
        except subprocess.TimeoutExpired:
            return "timeout"
    return None
