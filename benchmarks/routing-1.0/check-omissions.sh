#!/usr/bin/env bash
# Keep the paid runner frozen. Build the same sandbox and inject only a loopback response fault.
source scripts/sdk.sh
unset CODETWILL_EVAL_KEY
export CODETWILL_TEST_ZIP="${1:?path to the SDK zip}"
mkdir -p build/eval
tmp=$(mktemp -d "$PWD/build/eval/omission.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
lib="$tmp/assistant.jar"
CODETWILL_TEST_SHA=$(python3 -B scripts/test_artifact.py "$lib")
export CODETWILL_TEST_SHA CODETWILL_TEST_JAR="$lib"
javac -d "$tmp/probe" tests/eval/BudgetProbe.java
printf 'Premain-Class: sandbox.BudgetProbe\n' > "$tmp/manifest"
jar --create --file "$tmp/probe.jar" --manifest "$tmp/manifest" -C "$tmp/probe" .
"$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" tests/eval/{Evaluation,Paired,Verify}.kt -d "$tmp/classes"
jar --create --file "$tmp/eval.jar" -C "$tmp/classes" . -C tests/eval META-INF
export KOTLINC PYCHARM_HOME EVAL_CP="$CP" EVAL_RUNNER="$tmp/eval.jar"
python3 -B - <<'PY'
from contextlib import ExitStack
from pathlib import Path
import sys
import tempfile
from unittest.mock import patch

sys.path.insert(0, "benchmarks/routing-1.0")
import delta


def callers_only(prompt, task, faulty):
    assert task["group"] == "retrieval"
    # The test double drops the declaration from the reference answer, keeping the caller list intact.
    # The plugin sees this list and the original user prompt. It gets no expected declaration or test ID.
    if "Tool find_references" not in prompt:
        return {"tools": [{"tool": op, "query": task["symbol"]} for op in ("find_symbol", "find_references")]}
    declaration, *calls = task["citations"]
    assert declaration.startswith("data/") and calls and all(c.startswith("app/") for c in calls)
    return "\n".join(f"`{row}`" for row in calls)


lock, original = delta.baseline()
bank = delta.release.routing_suite
block = original[6]
ids = [k for k in block["planned"] if bank.cases[k]["group"] == "retrieval"]
assert len(ids) == 12
with ExitStack() as stack, patch.object(delta.runner, "routing_reply", callers_only):
    root = Path(stack.enter_context(tempfile.TemporaryDirectory(dir=Path.cwd() / "build/eval")))
    data = delta.run_block(6, block, ids, delta.LIMIT, False, root, stack, lock["candidates"])
assert data["mode"] == "offline" and data["suiteVersion"] == block["suiteVersion"]
cases = data["runs"][0]["cases"]
assert len(cases) == len(ids) and {c["id"] for c in cases} == set(ids)
print("Synthetic omissions", sum(c["passed"] for c in cases), "/ 12, loopback requests",
      sum(c["metrics"]["rounds"] for c in cases))
for c in cases:
    assert c["passed"] and c["metrics"]["rounds"] == 1, c["id"]
    assert c["metrics"]["traces"][0].get("repairs", {}).get("DECLARATION") == 1, c["id"]
    assert c["coveredLines"] == sorted(bank.cases[c["id"]]["citations"]), c["id"]
PY
