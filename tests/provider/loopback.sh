#!/usr/bin/env bash
# Run after scripts/test.sh. The alternate backend origins exist only in the test JVM.
set -euo pipefail
source "$(dirname "$0")/../../scripts/sdk.sh"
lib=build/local/Assistant/lib/assistant.jar
if [[ ! -f "$lib" ]]; then
    echo 'Run scripts/test.sh first.' >&2
    exit 1
fi
tmp=$(mktemp -d build/provider.XXXXXX)
trap 'rm -rf "$tmp"' EXIT
python3 - "$tmp/Model.kt" <<'PY'
from pathlib import Path
import sys

src = Path('core/src/main/kotlin/dev/luke/assistant/Model.kt').read_text()
for origin, path in [('https://api.openai.com/v1', 'openai'), ('https://api.deepseek.com', 'deepseek'),
                     ('https://openrouter.ai/api/v1', 'router')]:
    if src.count(origin) != 1:
        raise SystemExit('Unexpected origin in Model.kt')
    src = src.replace(origin, 'http://127.0.0.1:${System.getProperty("fixture.port")}/' + path)
Path(sys.argv[1]).write_text(src)
PY
"$KOTLINC" -jvm-target 25 -Xfriend-paths="$lib" -classpath "$lib:$CP" \
    "$tmp/Model.kt" tests/provider/RouterLoopback.kt -d "$tmp/loopback.jar"
java --add-modules jdk.httpserver -cp "$tmp/loopback.jar:$lib:$CP" dev.luke.assistant.RouterLoopbackKt
