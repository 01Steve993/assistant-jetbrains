"""Settle complete, matched 1.1 attempts. Keep historical evidence and simulated results outside measured gates."""
from collections import defaultdict
from decimal import Decimal
import json
import re

from paired_report import check_timing, compare_prefix
from release_eval import remaining, routing_suite, save, sha
from release_report import changes, compare, interval, p95, summarize
from routing_report import interruption, validate_route


def gate(fixed, auto):
    quality = all(auto[s][k] >= fixed[s][k] for s in ("overall", "high") for k in ("passed", "majority", "stable"))
    old, new = (a["overall"]["costPerSuccess"] for a in (fixed, auto))
    p, q = (a["latency"]["total"] for a in (fixed, auto))
    latency = q * 5 <= p * 6 if p and q is not None else None
    ratio = Decimal(str(new)) / Decimal(str(old)) if old and new is not None else None
    return dict(quality=quality, latency=latency, p95Ratio=q / p if latency is not None else None,
                savingsFraction=float(1 - ratio) if ratio is not None else None,
                preservesAndSaves=(quality and latency and ratio <= Decimal("0.90"))
                if ratio is not None and latency is not None else None)


def branch(switched, kept):
    change = check_timing("delayed", switched)
    if (change is None or (switched["id"], switched["trial"]) != (kept["id"], kept["trial"])
            or switched["proof"]["reused"] != 0 or change >= kept["metrics"]["rounds"]):
        raise ValueError("只能为实际换模的相同题次比较未换模续跑")
    check_timing("keep", kept)
    compare_prefix(switched, kept, change)
    def suffix(row):
        return sum(t["charge"]["amount"] for t in row["metrics"]["traces"][change:])
    return dict(rescued=switched["passed"] and not kept["passed"], lost=kept["passed"] and not switched["passed"],
                reused=change, keepUSD=suffix(kept), switchUSD=suffix(switched))


def reference_charge(rates, usage):
    # The two direct pools have read-cache prices and no write or long-context tiers.
    if (not usage or any(type(usage.get(k)) is not int or usage[k] < 0 for k in ("input", "output"))
            or usage.get("cacheWrite")):
        raise ValueError("缺少可复算的直连用量")
    price = rates.get("cachedInput", rates["input"])
    hits = usage.get("cachedInput")
    if hits is None and (usage["input"] == 0 or price == rates["input"]):
        hits = 0
    if type(hits) is not int or not 0 <= hits <= usage["input"]:
        raise ValueError("直连缓存用量未知或无效")
    total = rates["input"] * (usage["input"] - hits) + price * hits + rates["output"] * usage["output"]
    return total / Decimal(1_000_000)


def validate_attempt(row, run, models, source):
    task = routing_suite.cases[row["id"]]
    m = row["metrics"]
    manual = run["strategy"] == "fixed"
    shared = row.get("proof", {}).get("reused", 0)
    if (task["split"] != "release" or type(row["trial"]) is not int or row["trial"] != 1
            or any(row[k] != task[k] for k in ("language", "risk", "family", "group"))
            or type(row["passed"]) is not bool or row["passed"] == bool(row.get("reason"))
            or row.get("reason") == "pending_tests" or m["routed"] is not (not manual)
            or bool(m.get("routeReason")) == manual or not 1 <= m["rounds"] <= 6
            or type(shared) is not int or not 0 <= shared < m["rounds"]
            or (shared > 0) != (run["strategy"] == "keep")):
        raise ValueError("题次、路由或最终判分证据不符")
    if row["passed"] and task["mode"] == "ask":
        required = ("citations", "array", "values") if task["group"] == "qa" else ("citations",)
        if (row.get("coveredLines") != sorted(task["citations"]) or row.get("sourceCoverage") != 1
                or any(row.get("checks", {}).get(k) is not True for k in required)):
            raise ValueError("缺少问答判分或逐行输入证据")
    if row["passed"] and task["mode"] == "edit" and row.get("checks") != dict(behavior=True, missed=[]):
        raise ValueError("缺少行为或风格验收证据")
    validate_route(run, m, models)
    if not manual:
        proof = row["proof"]
        first = next((i for i, t in enumerate(m["traces"], 1) if t.get("upgradeEligible") is True), None)
        if proof.get("first") != first or first is not None and (type(proof["first"]) is not int or m["risk"] != "HIGH"):
            raise ValueError("首个符合换模条件的错误记录不匹配")
        check_timing("keep" if shared else "delayed", row)
        frames = proof["digests"]
        if len(frames) != m["rounds"] and not (len(frames) == m["rounds"] - 1 and
                m["traces"][-1].get("issue") in ("EMPTY_RESPONSE", "OUTPUT_LIMIT")):
            raise ValueError("缺少自动策略请求及响应凭据")
    else:
        frames = []
    requests = row["requestDigests"]
    if (len(requests) != m["rounds"] - shared or
            any(not re.fullmatch("[0-9a-f]{64}", d) for d in requests + frames)):
        raise ValueError("请求记录与实际计费轮次不符")
    charges = []
    for trace in m["traces"]:
        allowed = models[trace["model"]].get("efforts", [])
        if trace["effort"] not in allowed and not (source == "reported" and trace["effort"] == "DEFAULT"):
            raise ValueError("实际推理档位超出候选声明")
        charge = trace.get("charge")
        if (not charge or charge["currency"] != "USD" or type(charge["amount"]) not in (int, Decimal)
                or charge["amount"] < 0 or source and charge["source"] != source):
            raise ValueError("单轮费用或计费来源未知，不能结算")
        if source == "reference" and charge["amount"] != reference_charge(models[trace["model"]]["rates"], trace.get("usage")):
            raise ValueError("直连用量与冻结单价复算不符")
        charges.append(charge["amount"])
    if m.get("cost") != sum(charges):
        raise ValueError("任务费用与逐轮金额不符")
    return sum(charges[shared:])


def validate(lock, fingerprint, n, path, allowance):
    data, runs, _ = compare["read_report"](path)
    live = lock["mode"] == "live"
    block = lock["blocks"][n]
    service = block["backend"]
    frozen = lock["candidates"][service] if live else dict(base="loopback")
    expected = dict(manifest=fingerprint, mode=lock["mode"], backend=service if live else "scripted",
                    suite="routing", split="release", planned=[t["id"] for t in lock["tasks"]], repeat=1,
                    protocol=lock["protocol"], suiteVersion=lock["suiteVersion"],
                    comparisonTrial=block["trial"], maxRounds=6, parallel=lock["parallel"], currency="USD",
                    evidenceVersion="bundled", base=frozen["base"], ide=lock["environment"]["ide"], budget=allowance,
                    pluginSha256=lock["artifact"]["pluginSha256"], zipSha256=lock["artifact"]["zipSha256"])
    branches = data["branches"]
    keep = dict(strategy="keep", cases=branches)
    if any(data.get(k) != v for k, v in expected.items()) or interruption(dict(data, runs=[*runs, keep])):
        raise ValueError("批次中断、历史记录混入或冻结条件不符")
    ids = lock["pools"][service] if live else lock["replay"]
    if ([m["id"] for m in data["catalog"]] != ids or
            live and data["catalog"] != json.loads(json.dumps(frozen["catalog"]), parse_float=Decimal)):
        raise ValueError("实际服务目录或费率发生变化")
    manual = lock["fixed"][service] if live else [ids[0], "default"]
    if [(r["strategy"], r["model"], r["effort"]) for r in runs] != [
            ("fixed", *manual), ("adaptive", "auto-adaptive", "auto")]:
        raise ValueError("固定策略与自动策略不匹配")
    models = {m["id"]: m for m in data["catalog"]}
    source = ("reported" if service == "openrouter" else "reference") if live else None
    spent = sum((validate_attempt(row, run, models, source) for run in (*runs, keep)
                 for row in run["cases"]), Decimal(0))
    switched = {row["id"]: row for row in runs[1]["cases"]
                if any(t.get("upgrade") for t in row["metrics"]["traces"])}
    if len(switched) != len(branches) or set(switched) != {row["id"] for row in branches}:
        raise ValueError("实际换模与原模型分支缺失、重复或多余")
    data["forks"] = {row["id"]: branch(switched[row["id"]], row) for row in branches}
    if spent > allowance or data.get("knownSpend") != spent:
        raise ValueError("扣除共享前缀后的费用与预算或账本不符")
    return data


def compare_family(tasks, blocks, live):
    arms = [defaultdict(list), defaultdict(list)]
    forks = []
    for block in blocks:
        for group, run in zip(arms, block["runs"]):
            for row in run["cases"]:
                group[row["id"]].append(row)
        forks.extend(dict(item, id=k, trial=block["comparisonTrial"]) for k, item in block["forks"].items())
    fixed, auto = (summarize(group, tasks) for group in arms)
    by_language = {}
    for lang in sorted({task["language"] for task in tasks.values()}):
        subset = {k: t for k, t in tasks.items() if t["language"] == lang}
        by_language[lang] = changes(*arms, subset)
        for arm, summary in zip(arms, (fixed, auto)):
            summary["breakdown"][lang]["p95Ms"] = p95(c["metrics"]["durationMs"] for k in subset for c in arm[k])
    # No observed switch gives no evidence of benefit or harm.
    effects = [(int(t["lost"]), int(t["rescued"]), tasks[t["id"]]["origin"].split("/pull/")[0]) for t in forks]
    def total(k):
        return sum(f[k] for f in forks) if forks else None
    eligible = sum(row["proof"].get("first") is not None for rows in arms[1].values() for row in rows)
    switched = dict(eligibleFirstErrors=eligible, attempts=len(forks), rescued=total("rescued"),
                    lost=total("lost"), interval95=interval(effects),
                    reusedRequests=total("reused"), switchSuffixUSD=total("switchUSD"), keepSuffixUSD=total("keepUSD"),
                    additionalRequests=sum(r["metrics"]["rounds"] - r["proof"]["reused"]
                                           for b in blocks for r in b["branches"]), details=forks)
    return dict(fixed=fixed, auto=auto, paired=changes(*arms, tasks), pairedByLanguage=by_language,
                switches=switched, manualSwitches=fixed["upgrades"],
                measuredGate=gate(fixed, auto) if live else None)


def audit(root, lock, fingerprint):
    def read(path):
        return json.loads(path.read_bytes())
    if read(root / "started.json")["manifest"] != fingerprint:
        raise ValueError("执行前确认的清单已变化")
    stop = read(root / "stopped.json")
    if stop["completed"] != len(lock["blocks"]):
        raise ValueError("本批中断，剩余计费未知，不能给出门槛结论")
    spent = Decimal(0)
    groups = defaultdict(list)
    hashes = []
    for n, block in enumerate(lock["blocks"]):
        path = root / f"{n:02}.json"
        allowance = remaining(Decimal(lock["budgetUSD"] or "100"), spent)
        data = validate(lock, fingerprint, n, path, allowance)
        spent += data["knownSpend"]
        receipt = read(root / f"{n:02}.receipt.json")
        hashes.append(sha(path.read_bytes()))
        if hashes[-1] != receipt["digest"] or Decimal(receipt["cumulativeUSD"]) != spent:
            raise ValueError("回执与原始报告或累计费用不一致")
        groups[block["backend"]].append(data)
    if spent != Decimal(stop["settledBlocksUSD"]) or str(spent) != stop["totalUSD"]:
        raise ValueError("判分器或总账不一致")
    live = lock["mode"] == "live"
    tasks = {t["id"]: t for t in lock["tasks"]}
    families = {}
    for service, blocks in groups.items():
        result = compare_family(tasks, blocks, live)
        source = ("reported" if service == "openrouter" else "reference") if live else "simulated"
        families[service] = result | dict(costSource=source, settledUSD=sum(b["knownSpend"] for b in blocks))
    summary = dict(mode=lock["mode"], manifest=fingerprint, fingerprints=hashes, historicalReuse=0,
                   logicalAttempts=lock["logicalAttempts"], families=families)
    summary = json.loads(json.dumps(summary, allow_nan=False, default=str))
    dest = root / "summary.json"
    if dest.exists():
        if read(dest) != summary:
            raise ValueError("汇总不一致，保留原件")
    else:
        save(dest, summary)
    print(dest, lock["mode"], flush=True)
    return summary
