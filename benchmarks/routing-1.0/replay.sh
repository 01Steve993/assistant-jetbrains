#!/usr/bin/env bash
# One input batch of visible tasks, one JSON decision per output line. No service credential needed.
source scripts/sdk.sh
unset CODETWILL_EVAL_KEY
mkdir -p build/eval
tmp=$(mktemp -d "$PWD/build/eval/replay.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT
CODETWILL_TEST_ZIP="${1:?SDK ZIP}" python3 -B scripts/test_artifact.py "$tmp/assistant.jar" >/dev/null
classpath="$tmp/assistant.jar:$CP"
"$KOTLINC" -jvm-target 25 -classpath "$classpath" benchmarks/routing-1.0/Replay.kt -d "$tmp/probe.jar"
java -cp "$tmp/probe.jar:$classpath" ReplayKt
