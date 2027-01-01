#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/sdk.sh"
scripts/build.sh
lib=build/local/Assistant/lib/assistant.jar
"$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" tests/offline -d build/local/tests.jar
java --add-modules jdk.httpserver -cp "build/local/tests.jar:$lib:$CP" dev.luke.assistant.ChecksKt
