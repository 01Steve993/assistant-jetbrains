#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/sdk.sh"
stage=build/local/Assistant
mkdir -p "$stage/lib" build/distributions
tmp="$(mktemp -d "$PWD/build/local/compile.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT
"$KOTLINC" -J-Xmx1800m -jvm-target 25 -jvm-default=no-compatibility -classpath "$CP" core/src/main/kotlin languages src/main/kotlin -d "$tmp/classes"
jar --create --file "$stage/lib/assistant.jar" -C "$tmp/classes" . -C src/main/resources . -C . LICENSE
version=$(sed -n 's/.*<version>\(.*\)<\/version>.*/\1/p' src/main/resources/META-INF/plugin.xml)
out="$PWD/build/distributions/assistant-$version.zip"
(cd build/local && zip -q -X -r "$tmp/dist.zip" Assistant)
mv "$tmp/dist.zip" "$out"
echo "$out"
