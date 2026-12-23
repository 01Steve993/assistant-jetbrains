#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/sdk.sh"
lib=build/local/Assistant/lib/assistant.jar
if [ ! -f "$lib" ]; then scripts/build.sh; fi
mkdir -p build/smoke
"$KOTLINC" -jvm-target 25 -classpath "$lib:$CP" tests/smoke/*.kt -d build/smoke/classes
jar --create --file build/smoke/test.jar -C build/smoke/classes . -C tests/smoke META-INF
if [ "$#" -eq 0 ]; then set -- "$PYCHARM_HOME"; fi
python3 scripts/smoke.py "$@"
