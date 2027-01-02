"""Reconstruct three policies from a single live prefix and bill only unique requests."""
from collections import defaultdict
from decimal import Decimal
import re

from routing_report import ALLOWED, interruption, validate_route


def compare_prefix(source, branch, count):
    a, b = source["proof"], branch["proof"]
    if (not 0 < count <= len(a["digests"]) or count != b["reused"] or a["first"] != b["first"]
            or a["digests"][:count] != b["digests"][:count]):
        raise ValueError("共享前缀不一致")
    for index in range(count):
        x, y = (c["metrics"]["traces"][index] for c in (source, branch))
        if any(x.get(k) != y.get(k) for k in ("model", "effort", "issue", "outputLimit", "usage", "charge", "finished")):
            raise ValueError("共享请求的模型、校验或账单不一致")
        if [t["name"] for t in x["tools"]] != [t["name"] for t in y["tools"]]:
            raise ValueError("共享检索过程不一致")


def check_timing(strategy, case):
    traces = case["metrics"]["traces"]
    first = case["proof"].get("first")
    changed = next((i for i, t in enumerate(traces) if "upgrade" in t), None)
    if first is not None and (first not in range(1, len(traces)) or traces[first - 1].get("issue") not in ALLOWED):
        raise ValueError("首次可升级错误无效")
    if strategy == "immediate" and (changed is None or changed != first):
        raise ValueError("直接升级的轮次错误")
    if strategy == "keep" and changed is not None:
        raise ValueError("原模型组发生换模")
    if strategy == "delayed" and changed is not None:
        issue = traces[changed]["upgrade"]
        if (first is None or changed <= first or issue not in ALLOWED or traces[changed - 1].get("issue") != issue
                or (changed != first + 1 and traces[first - 1]["issue"] != issue)):
            raise ValueError("换模前没有同类错误复现或连续校验失败")
    return changed


def reconstruct(report):
    """Sparse storage: a missing keep row is valid only when delayed never switched."""
    if interruption(report):
        raise ValueError("不能用中断的批次配对")
    n = report["repeat"]
    names = ("delayed", "immediate", "keep")
    if ([run["strategy"] for run in report["runs"]] != list(names) or n != 6
            or len(set(report["planned"])) != 72 or report["backend"] != "openrouter"
            or report["mode"] != "live" or report["currency"] != "USD" or report["maxRounds"] != 6):
        raise ValueError("同源对照参数不一致")
    pool = {m["id"] for m in report["catalog"]}
    actual = Decimal(0)
    requests = 0
    by_arm = {k: {} for k in names}
    for run in report["runs"]:
        arm = run["strategy"]
        for row in run["cases"]:
            key = row["id"], row["trial"]
            if key in by_arm[arm] or not isinstance(row["passed"], bool) or row.get("reason") == "pending_tests":
                raise ValueError("存在重复或未判分的尝试")
            by_arm[arm][key] = row
            m, proof = row["metrics"], row["proof"]
            validate_route(run, m, pool)
            check_timing(arm, row)
            traces = m["traces"]
            shared = proof["reused"]
            if (not 0 <= shared < len(traces) or len(proof["digests"]) not in (len(traces), len(traces) - 1)
                    or (len(proof["digests"]) < len(traces) and traces[-1].get("issue") not in ("EMPTY_RESPONSE", "OUTPUT_LIMIT"))
                    or any(not re.fullmatch("[0-9a-f]{64}", h) for h in proof["digests"])):
                raise ValueError("请求凭据缺失")
            bills = [t["charge"] for t in traces]
            if (any(b["currency"] != "USD" or b["source"] != "reported" or b["amount"] < 0 for b in bills)
                    or m["cost"] != sum(b["amount"] for b in bills)):
                raise ValueError("缺少服务账单或分轮金额不一致")
            actual += sum(b["amount"] for b in bills[shared:])
            requests += len(traces) - shared
    if actual != report["knownSpend"] or actual > report["budget"]:
        raise ValueError("扣除共享请求后的费用不一致")

    main, incidents = [], []
    required = defaultdict(set)
    delayed, immediate, keep = (by_arm[k] for k in names)
    for name in report["planned"]:
        for trial in range(1, n + 1):
            key = name, trial
            root = delayed[key]
            if root["proof"]["reused"] != 0:
                raise ValueError("独立起点不可复用")
            first = root["proof"].get("first")
            required["delayed"].add(key)
            if first is None:
                main.append({arm: root for arm in names})
                continue
            forks = []
            for branch in range(3):
                child = name, trial + n * branch
                required["delayed"].add(child)
                required["immediate"].add(child)
                d, i = delayed[child], immediate[child]
                if branch:
                    compare_prefix(root, d, first)
                compare_prefix(root, i, first)
                switch = check_timing("delayed", d)
                k = d
                if switch is not None:
                    required["keep"].add(child)
                    k = keep[child]
                    compare_prefix(d, k, switch)
                forks.append(dict(keep=k, immediate=i, delayed=d))
            incidents.append(forks)
            main.append(forks[0])
    if any(set(by_arm[arm]) != required[arm] for arm in names):
        raise ValueError("存在未配对分支")
    return main, incidents, requests


def render_paired(report):
    if interruption(report):
        return "同源纠错批次未完成，不能比较策略。\n"
    main, incidents, count = reconstruct(report)
    lines = ["# 同源首次失败对照", "",
             f'{count} 次独立请求，服务合计 {report["knownSpend"]} 美元。只计费一次，策略费用按单独使用该策略计算。',
             "", "|策略|主卷通过|6 次全过|同源续跑通过|3 次全过|失败后费用|", "|---|---:|---:|---:|---:|---:|"]
    for arm in ("keep", "immediate", "delayed"):
        wins = defaultdict(int)
        for row in main:
            wins[row[arm]["id"]] += row[arm]["passed"]
        rows = [r[arm] for case in incidents for r in case]
        stable = sum(all(r[arm]["passed"] for r in case) for case in incidents)
        cost = sum(t["charge"]["amount"] for r in rows for t in r["metrics"]["traces"][r["proof"]["first"]:])
        lines.append(f'|{arm}|{sum(wins.values())}/{len(main)}|{sum(v == 6 for v in wins.values())}/{len(wins)}|'
                     f'{sum(r["passed"] for r in rows)}/{len(rows)}|{stable}/{len(incidents)}|{cost}|')
    return "\n".join(lines) + "\n"
