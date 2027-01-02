#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/sdk.sh"
if [[ "${1:-}" == "--help" || "${1:-}" == "-h" ]]; then exec python3 -B scripts/eval.py --help; fi
lib=build/local/Assistant/lib/assistant.jar
if [[ -z "${CODETWILL_TEST_ZIP:-}" && ( ! -f "$lib" || -n "$(find core/src/main/kotlin languages src/main -type f -newer "$lib" -print -quit)" ) ]]; then
    echo "请先运行 ./scripts/build.sh 构建当前版本。" >&2
    exit 2
fi
mkdir -p build/eval
runner=$(mktemp -d "$PWD/build/eval/runner.XXXXXX")
trap 'rm -rf "$runner"' EXIT
lib="$runner/assistant.jar"
CODETWILL_TEST_SHA=$(python3 -B scripts/test_artifact.py "$lib")
export CODETWILL_TEST_SHA CODETWILL_TEST_JAR="$lib"
script=scripts/eval.py
if [[ "${1:-}" == "--acceptance" ]]; then
    script=scripts/acceptance.py
    shift
fi
if [[ "$script" == scripts/acceptance.py || " $* " == *" --compare-auto "* ]]; then
    javac -d "$runner/probe" tests/eval/BudgetProbe.java
    printf 'Premain-Class: sandbox.BudgetProbe\n' > "$runner/manifest"
    jar --create --file "$runner/probe.jar" --manifest "$runner/manifest" -C "$runner/probe" .
fi
"$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" tests/eval/Evaluation.kt tests/eval/Paired.kt tests/eval/Verify.kt -d "$runner/classes"
jar --create --file "$runner/eval.jar" -C "$runner/classes" . -C tests/eval META-INF
KOTLINC="$KOTLINC" EVAL_CP="$CP" PYCHARM_HOME="$PYCHARM_HOME" EVAL_RUNNER="$runner/eval.jar" python3 -B "$script" "$@"
