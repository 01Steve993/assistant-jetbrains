"""Historical workload estimate only. No network, credential lookup, inference or budget approval."""
import argparse
import csv
from decimal import Decimal
import gzip
import json
from pathlib import Path
import sys

from acceptance import FIXED, verify
from release_eval import sha


DIRECT = Path("benchmarks/routing-v2/direct-dev.json.gz")
DIRECT_SHA = "f4d41807a9c9f2e66bd55e8a53bf3a8519d3deb0d2f6f9a603b1ea64eb609de5"
SUMMARY_SHA = "e72babdf263cdf35cc0bbb107c95476b84c3ae74ddbb13b6440e4b352c8fbb53"
ROUTER = Path("benchmarks/routing-1.0/evidence/paired.csv")
ROUTER_SHA = "ebe465b3f8fc80084f58a6923288797bc30060d6ae77b8df8b460e2df01cc981"


def checked(path, expected):
    data = path.read_bytes()
    if sha(data) != expected:
        raise ValueError("历史账目与已核对的来源不符")
    return data


def estimate(tasks, summary):
    rows = csv.DictReader(checked(ROUTER, ROUTER_SHA).decode().splitlines())
    release = [r for r in rows if r["suite"] == "release"]
    if (len(release) != 216 or {(r["id"], int(r["trial"])) for r in release} !=
            {(t["id"], n) for t in tasks for n in (1, 2, 3)}):
        raise ValueError("历史回归样本与冻结题次不符")
    # The direct development archive contains fixed controls only. Its Auto totals are a separate aggregate.
    direct = json.loads(gzip.decompress(checked(DIRECT, DIRECT_SHA))) if DIRECT.is_file() else {}
    auto = {}
    if summary is not None:
        rows = csv.DictReader(checked(summary, SUMMARY_SHA).decode("utf-8-sig").splitlines())
        auto = {r["API"]: Decimal(r["美元"]) for r in rows if r["配置"] == "智能路由" and int(r["作答数"]) == 216}
    families = {}
    for service in ("deepseek", "openai"):
        fixed = None
        if service in direct:
            history = direct[service]
            control, = [r for r in history["runs"] if [r["model"], r["effort"]] == FIXED[service]]
            if history["split"] != "dev" or control["strategy"] != "fixed" or len(control["cases"]) != 216:
                raise ValueError("缺少完整的历史直连开发卷固定组")
            fixed = sum(Decimal(str(c["metrics"]["cost"])) for c in control["cases"])
        families[service] = dict(source="dev-reference", fixedUSD=fixed, autoUSD=auto.get(service))
    families["openrouter"] = dict(source="1.0-release-reported", fixedUSD=sum(Decimal(r["fixedUSD"]) for r in release),
                                   autoUSD=sum(Decimal(r["newUSD"]) for r in release))
    costs = [group[k] for group in families.values() for k in ("fixedUSD", "autoUSD")]
    return dict(basis="historical prices and usage only", attemptsPerArm=216, reusedAttempts=0,
                families=families, mainUSD=sum(costs) if None not in costs else None, branchUSD=None,
                sources=dict(direct=DIRECT_SHA if direct else None, auto=SUMMARY_SHA if auto else None, router=ROUTER_SHA))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("campaign", type=Path, help="本地冻结批次目录")
    parser.add_argument("--zip", type=Path, required=True)
    parser.add_argument("--direct-summary", type=Path, help="本地直连 72 题汇总 CSV，缺少时自动组费用未知")
    args = parser.parse_args()
    try:
        lock, fingerprint = verify(args.campaign, args.zip)
        result = estimate(lock["tasks"], args.direct_summary)
        print(json.dumps(dict(result, manifest=fingerprint), indent=2, default=str))
    except (OSError, ValueError, KeyError) as ex:
        sys.exit(str(ex))
