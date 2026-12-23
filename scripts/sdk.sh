#!/usr/bin/env bash
# Source this file to build against an unpacked IntelliJ distribution.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
AS_HOME="${AS_HOME:-$HOME/Applications/Android Studio.app/Contents}"
IDEA_HOME="${IDEA_HOME:-$HOME/Applications/IntelliJ IDEA.app/Contents}"
PYCHARM_HOME="${PYCHARM_HOME:-$HOME/Applications/PyCharm.app/Contents}"
IDE_HOME="${IDE_HOME:-$AS_HOME}"
if [ -z "${JAVA_HOME:-}" ]; then
    export JAVA_HOME="$IDE_HOME/jbr/Contents/Home"
    if [ ! -d "$JAVA_HOME" ]; then export JAVA_HOME="$IDE_HOME/jbr"; fi
fi
export PATH="$JAVA_HOME/bin:$PATH"
KOTLINC="${KOTLINC:-$AS_HOME/plugins/Kotlin/kotlinc/bin/kotlinc}"
if [ ! -x "$KOTLINC" ]; then KOTLINC="$(command -v kotlinc || true)"; fi
test -x "$KOTLINC" && test -f "$IDE_HOME/lib/intellij.platform.core.jar" || {
  echo "Set IDE_HOME to the SDK root (containing lib/), JAVA_HOME to JDK 25 and KOTLINC to kotlinc 2.4." >&2; exit 1;
}
CP=$(printf '%s:' "$IDE_HOME"/lib/*.jar)
CP="${CP%:}"
