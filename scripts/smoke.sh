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
if [[ "$tests" == tests/smoke ]]; then sources+=(tests/offline/ExecutionChecks.kt); fi
if [[ "$tests" == tests/migration ]]; then
    case "$(unzip -p "$lib" META-INF/plugin.xml)" in
        *'<version>0.6.0</version>'*) sources+=(tests/migration/v0/State.kt tests/migration/legacy/Prediction.kt) ;;
        *'<version>1.0.0</version>'*) sources+=(tests/migration/v1/State.kt tests/migration/legacy/Prediction.kt) ;;
        *'<version>1.1.0</version>'*) sources+=(tests/migration/v1/State.kt tests/migration/v11/Prediction.kt) ;;
        *) echo "Expected a 0.6.0, 1.0.0 or 1.1.0 migration package" >&2; exit 1 ;;
    esac
fi
if [[ "$tests" == tests/perf ]]; then sources+=(tests/smoke/IdeSetup.kt tests/smoke/InlineStream.kt tests/smoke/Retrieval.kt); fi
"$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" "${sources[@]}" -d "$runner/classes"
jar --create --file "$runner/test.jar" -C "$runner/classes" . -C tests/smoke META-INF
if [ "$#" -eq 0 ]; then set -- "$PYCHARM_HOME"; fi
python3 scripts/smoke.py "$@"
