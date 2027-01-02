#!/usr/bin/env bash
# Replay the pinned catalogs. Never call a provider or use a live evaluation key.
set -euo pipefail
source scripts/sdk.sh
unset CODETWILL_EVAL_KEY
work=$(mktemp -d "$PWD/build/preview.XXXXXX")
trap 'rm -rf "$work"' EXIT
export CODETWILL_TEST_ZIP="${1:?SDK ZIP}"
fingerprint=$(python3 -B scripts/test_artifact.py "$work/assistant.jar")
"$KOTLINC" -jvm-target 25 -classpath "$work/assistant.jar:$CP" tests/eval/Preview.kt -d "$work/preview.jar"
python3 -B - "$work/preview.jar:$work/assistant.jar:$CP" "$fingerprint" "${2:?Output JSON}" <<'PY'
from collections import Counter
from pathlib import Path
import sys, gzip, json, subprocess
sys.path.insert(0, "benchmarks/routing-1.0")
from replay import tasks
direct = json.loads(gzip.decompress(Path("benchmarks/routing-v2/direct-dev.json.gz").read_bytes()))
catalogs = {k:{field:v[field] for field in ("base","catalog")} for k,v in direct.items()}
catalogs["openrouter"] = json.loads(Path("benchmarks/release-1.0/live/manifest.json").read_text())["candidates"]
entries = dict(tasks())
payload = dict(directories=list(catalogs.values()), tasks=list(entries.values()))
output = subprocess.check_output(["java", "-cp", sys.argv[1], "sandbox.PreviewKt"], input=json.dumps(payload).encode())
rows = [json.loads(row) for row in output.splitlines()]
assert len(rows) == len(entries) * 3
result = dict(zipSha256=sys.argv[2], mode="offline", models={})
for i, provider in enumerate(catalogs):
    decisions = rows[i * len(entries):(i+1) * len(entries)]
    result["models"][provider] = dict(zip(entries, decisions))
    print(provider, len(decisions), dict(Counter(v["first"] for v in decisions)), "backups", sum(bool(v["backups"]) for v in decisions))
with Path(sys.argv[3]).open("x") as dest:
    json.dump(result, dest, ensure_ascii=False, indent=2)
    dest.write("\n")
PY
