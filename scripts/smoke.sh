#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/sdk.sh"
if [[ -z "${CODETWILL_TEST_ZIP:-}" && ! -f build/local/Assistant/lib/assistant.jar ]]; then scripts/build.sh; fi
mkdir -p build/smoke
runner=$(mktemp -d "$PWD/build/smoke/runner.XXXXXX")
trap 'rm -rf "$runner"' EXIT
lib="$runner/assistant.jar"
python3 -B scripts/test_artifact.py "$lib" >/dev/null
export CODETWILL_TEST_JAR="$lib"
tests=tests/smoke
if [[ -n "${MIGRATION_FROM:-}" ]]; then tests=tests/migration; fi
if [[ "${PERF_SMOKE:-}" == 1 ]]; then
    [[ "$tests" == tests/smoke && -z "${BASIC_ONLY:-}" ]] || exit 2
    tests=tests/perf
    export UI_SMOKE=1
fi
sources=("$tests"/*.kt)
if [[ "$tests" == tests/perf ]]; then sources+=(tests/smoke/IdeSetup.kt); fi
"$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" "${sources[@]}" -d "$runner/classes"
jar --create --file "$runner/test.jar" -C "$runner/classes" . -C tests/smoke META-INF
if [ "$#" -eq 0 ]; then set -- "$PYCHARM_HOME"; fi
python3 scripts/smoke.py "$@"
