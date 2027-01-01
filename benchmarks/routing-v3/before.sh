#!/usr/bin/env bash
# Record the previous plugin's choices and upgrade options without contacting providers.
set -euo pipefail
cd "$(dirname "$0")/../.."
source scripts/sdk.sh
lib="$1"
dir=benchmarks/routing-v3
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
"$KOTLINC" -jvm-target 25 -classpath "$lib:$CP" "$dir/Before.kt" -d "$tmp/replay.jar"
python3 -B - "$tmp/replay.jar:$lib:$CP" "$1" "$2" <<'PY'
from pathlib import Path
import hashlib, json, subprocess, sys
sys.path.insert(0, "tests/eval")
from routing_suite import cases

artifact, evidence = (Path(p).read_bytes() for p in sys.argv[2:])
lock = json.loads(evidence)["freeze"]
if hashlib.sha256(artifact).hexdigest() != lock["pluginSha256"]:
    sys.exit("请使用上一轮开发卷的原始插件包。")
ids = [k for k, t in cases.items() if t["split"] == "blind"]
fields = ("mode", "prompt", "history", "current", "attachments")
visible = [{f: cases[k][f] for f in fields if f in cases[k]} for k in ids]
payload = dict(base=lock["base"], catalog=lock["catalog"], inputs=visible)
result = subprocess.run(["java", "-cp", sys.argv[1], "BeforeKt", sys.argv[3]], input=json.dumps(payload),
                        text=True, check=True, stdout=subprocess.PIPE)
routes = [json.loads(line) for line in result.stdout.splitlines()]
assert len(routes) == len(ids) == 72
fingerprint = hashlib.sha256(json.dumps(dict(zip(ids, visible)), sort_keys=True).encode()).hexdigest()
json.dump(dict(plugin=lock["pluginSha256"], evidence=hashlib.sha256(evidence).hexdigest(),
               inputs=fingerprint, decisions=dict(zip(ids, routes))), sys.stdout, ensure_ascii=False, indent=2)
print()
PY
