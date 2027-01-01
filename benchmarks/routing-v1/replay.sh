#!/usr/bin/env bash
# Compare initial decisions only. No providers or stored credentials are used.
set -euo pipefail
cd "$(dirname "$0")/../.."
source scripts/sdk.sh
lib=build/local/Assistant/lib/assistant.jar
if [[ ! -f "$lib" || -n "$(find core/src/main/kotlin languages src/main -type f -newer "$lib" -print -quit)" ]]; then
    echo "请先运行 ./scripts/build.sh 构建当前版本。" >&2
    exit 2
fi
dir=benchmarks/routing-v1
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
"$KOTLINC" -jvm-target 25 -classpath "$lib:$CP" "$dir/Replay.kt" -d "$tmp/replay.jar"
python3 -B - "$tmp/replay.jar:$lib:$CP" <<'PY'
import csv, json, subprocess, sys
sys.path.insert(0, "tests/eval")
from routing_suite import cases

with open("benchmarks/routing-v1/dev.json") as f:
    batch = json.load(f)
ids = batch["planned"]
assert batch["mode"] == "live" and batch["split"] == "dev" and batch["repeat"] == 1 and not batch.get("stopReason")
assert len(ids) == len(set(ids)) == 72 and all(cases[k]["split"] == "dev" for k in ids)
fields = ("mode", "prompt", "history", "current", "attachments")
visible = [{field: cases[k][field] for field in fields if field in cases[k]} for k in ids]
payload = dict(base=batch["base"], catalog=batch["catalog"], inputs=visible)
result = subprocess.run(["java", "-cp", sys.argv[1], "ReplayKt"], input=json.dumps(payload),
                        text=True, check=True, stdout=subprocess.PIPE)
routes = [json.loads(line) for line in result.stdout.splitlines()]
assert len(routes) == len(ids)
fixed = {(run["model"], run["effort"].upper()): {c["id"]: c for c in run["cases"]}
         for run in batch["runs"] if run["strategy"] == "fixed"}
out = csv.writer(sys.stdout, lineterminator="\n")
out.writerow(["id", "expected_kind", "expected_risk", "run_kind", "run_risk", "new_kind", "new_risk",
              "legacy_model", "legacy_effort", "new_model", "new_effort", "same_configuration"])
for key, row in zip(ids, routes):
    task = cases[key]
    (observed,) = {(run[key]["metrics"]["kind"], run[key]["metrics"]["risk"]) for run in fixed.values()}
    old, new = row["legacy"], row["bundled"]
    matched = (new["model"], new["effort"]) in fixed
    out.writerow([key, task["group"], task["risk"], observed[0], observed[1].lower(), new["kind"], new["risk"].lower(),
                  old["model"], old["effort"], new["model"], new["effort"], int(matched)])
PY
