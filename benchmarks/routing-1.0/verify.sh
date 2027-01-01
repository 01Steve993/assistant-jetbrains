#!/usr/bin/env bash
# Build the unmodified comparison runner once for the whole incremental check.
source scripts/sdk.sh
tmp=$(mktemp -d "$PWD/build/eval/route-runner.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
lib="$tmp/assistant.jar"
export CODETWILL_TEST_ZIP=build/route1/dist/codetwill-1.0.0.zip
CODETWILL_TEST_SHA=$(python3 -B scripts/test_artifact.py "$lib")
export CODETWILL_TEST_SHA CODETWILL_TEST_JAR="$lib"
javac -d "$tmp/probe" tests/eval/BudgetProbe.java
printf 'Premain-Class: sandbox.BudgetProbe\n' > "$tmp/manifest"
jar --create --file "$tmp/probe.jar" --manifest "$tmp/manifest" -C "$tmp/probe" .
"$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" tests/eval/{Evaluation,Paired,Verify}.kt -d "$tmp/classes"
jar --create --file "$tmp/eval.jar" -C "$tmp/classes" . -C tests/eval META-INF
export KOTLINC PYCHARM_HOME EVAL_CP="$CP" EVAL_RUNNER="$tmp/eval.jar"
python3 -B benchmarks/routing-1.0/delta.py run "$@"
