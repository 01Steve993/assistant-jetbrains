#!/usr/bin/env bash
# No inference or credentials. Recreate a cost estimate from two read-only catalog snapshots.
set -euo pipefail
unset CODETWILL_EVAL_KEY
source "$(dirname "$0")/../../scripts/sdk.sh"
folder=benchmarks/release-1.0
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
python3 -B "$folder/estimate.py" --visible >"$work/visible.json"
for side in old new; do
  archive=$3
  if [[ "$side" = new ]]; then archive=$4; fi
  lib="$work/$side.jar"
  CODETWILL_TEST_ZIP="$archive" python3 -B scripts/test_artifact.py "$lib" >&2
  "$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" \
    "$folder/Forecast.kt" -d "$work/forecast-$side.jar"
  java -cp "$work/forecast-$side.jar:$lib:$CP" ForecastKt "$1" "$work/visible.json" >"$work/$side.json"
done
python3 -B "$folder/estimate.py" "$1" "$2" "$work/old.json" "$work/new.json"
