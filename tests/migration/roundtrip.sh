#!/usr/bin/env bash
# Run from the project root. Each step uses a new headless IDE and the exact ZIP supplied.
set -euo pipefail
if [[ $# -lt 2 ]]; then
    echo "Usage: tests/migration/roundtrip.sh old.zip new.zip [rollback.zip ...]" >&2
    exit 2
fi
previous=seed
for package in "$@"; do
    output=$(MIGRATION_FROM="$previous" CODETWILL_TEST_ZIP="$package" scripts/smoke.sh) || {
        printf '%s\n' "$output" >&2
        exit 1
    }
    printf '%s\n' "$output"
    previous=$(printf '%s\n' "$output" | sed -n 's|^Testing [^/]*/|/|p')
    [[ "$previous" == "$PWD/build/smoke/"* && -f "$previous/result.txt" ]] || exit 1
done
