#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/sdk.sh"
mkdir -p build/reports
scratch=$(mktemp -d "$PWD/build/reports/probe.XXXXXXXX")
trap 'rm -rf "$scratch"' EXIT
lib="$scratch/assistant.jar"
python3 -B scripts/test_artifact.py "$lib"
"$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" tests/probes/ContextProbe.kt -d "$scratch/probe.jar"
java -cp "$scratch/probe.jar:$lib:$CP" dev.luke.assistant.ContextProbeKt
