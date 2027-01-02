#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/../../scripts/sdk.sh"
[[ $# == 2 ]] || { echo "Usage: bash tests/perf/history.sh baseline.zip candidate.zip" >&2; exit 2; }
mkdir -p build
work=$(mktemp -d "$PWD/build/pressure.XXXXXX")
trap 'rm -rf "$work"' EXIT
printf 'zip\twindow\tpass\tinputUnits\treservedOutput\tsummaries\tsummaryInputUnits\tretainedOf6\tcopies\n'
for zip in "$@"; do
    lib="$work/assistant.jar"
    digest=$(CODETWILL_TEST_ZIP="$zip" python3 -B scripts/test_artifact.py "$lib")
    "$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" tests/perf/history/Replay.kt -d "$work/replay.jar"
    java -cp "$work/replay.jar:$lib:$CP" dev.luke.assistant.ReplayKt | awk -v sha="$digest" '{ print sha "\t" $0 }'
    rm "$lib" "$work/replay.jar"
done
