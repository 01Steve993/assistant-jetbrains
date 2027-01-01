"""Paired, task-clustered comparisons. Only complete live ledgers can support a release decision."""
from collections import Counter, defaultdict
import csv
from decimal import Decimal
import gzip
import json
import math
from pathlib import Path
import random
import runpy

from release_eval import MODELS, report_path, inventory, remaining, routing_suite, save, schedule, sha

compare = runpy.run_path(str(Path(__file__).with_name("compare-evals.py")))
ARMS = "ABCD"
CONTRASTS = (("A", "B"), ("C", "D"), ("B", "D"))


def validate_block(lock, n, path, allowance):
    block = lock["blocks"][n]
    report, runs, _ = compare["read_report"](path)
    artifact = lock["artifacts"][block["build"]]
    manifest = lock["tasks"][block["split"] or block["suite"]]
    live = lock["mode"] == "live"
    ids = [m["id"] for m in report["catalog"]]
    required = dict(suite=block["suite"], split=block["split"], mode=lock["mode"], backend="openrouter" if live else "scripted",
                    base=lock["candidates"]["base"], ide=lock["environment"]["ide"], zipSha256=artifact["zipSha256"],
                    pluginSha256=artifact["pluginSha256"], evidenceVersion="bundled", repeat=1, comparisonTrial=block["trial"],
                    maxRounds=6, parallel=lock["parallel"], currency="USD", budget=allowance,
                    planned=[t["id"] for t in manifest])
    if any(value != report.get(k) for k, value in required.items()) or report.get("stopReason"):
        raise ValueError("验收区块不完整，或清单、执行环境与冻结条件不符")
    if live:
        expected = json.loads(json.dumps(lock["candidates"]["catalog"]), parse_float=Decimal)
        if report["catalog"] != expected or ids != MODELS:
            raise ValueError("服务目录、档位或价格变更")
    elif ids != lock["candidates"]["replay"]:
        raise ValueError("模拟候选变化")
    if [(r["strategy"], r["model"], r["effort"]) for r in runs] != [
            ("fixed", ids[0], "default"), ("adaptive", "auto-adaptive", "auto")]:
        raise ValueError("比较组与预注册方案不符")
    spent = Decimal(0)
    for run in runs:
        auto = run["strategy"] == "adaptive"
        for case in run["cases"]:
            m = case["metrics"]
            if (m["routed"] is not auto or not 1 <= m["rounds"] <= 6 or not m.get("traces")
                    or (auto and not m.get("routeReason")) or case.get("reason") == "timeout"
                    or m["outcome"] in ("cancelled", "incomplete", "route_unavailable", "preflight_error")):
                raise ValueError("实际路由、任务终止原因或判分环境异常")
            if block["split"]:
                t = routing_suite.cases[case["id"]]
                if any(case[k] != t[k] for k in ("language", "risk", "family", "group")):
                    raise ValueError("任务属性改变")
                if case["passed"] and t["mode"] == "ask":
                    checks = case.get("checks", {})
                    required_checks = ("citations", "array", "values") if t["group"] == "qa" else ("citations",)
                    if sorted(t["citations"]) != case.get("coveredLines") or any(checks.get(k) is not True for k in required_checks):
                        raise ValueError("缺少问答或逐行证据")
                if case["passed"] and t["mode"] == "edit" and case.get("checks") != dict(behavior=True, missed=[]):
                    raise ValueError("缺少编辑行为与约束检查记录")
            charges = []
            for trace in m["traces"]:
                charge = trace.get("charge")
                if (not charge or charge["amount"] < 0 or charge["currency"] != "USD" or
                        live and charge["source"] != "reported" or trace["model"] not in ids or not trace.get("effort")
                        or not auto and (trace["model"] != ids[0] or trace["effort"] != "DEFAULT")):
                    raise ValueError("推理条件变化或单轮费用未知")
                charges.append(charge["amount"])
            if m.get("cost") != sum(charges):
                raise ValueError("任务账目与逐请求计费不符")
            spent += m["cost"]
    if spent > allowance or spent != report.get("knownSpend"):
        raise ValueError("区块费用超过余额或与累计值不符")
    return report


def validate_pair(left, right):
    compare["release_pair"]([compare["read_report"](p)[0] for p in (left, right)])


def score(outcomes, costs):
    if (not outcomes or any(len(t) != 3 for t in outcomes) or len(outcomes)*3 != len(costs)
            or any(type(value) is not bool for t in outcomes for value in t)):
        raise ValueError("每题需要完整的三次独立结果")
    hits = [sum(t) for t in outcomes]
    total = sum(costs) if None not in costs else None
    passed = sum(hits)
    return dict(tasks=len(hits), attempts=len(costs), passed=passed, majority=sum(n >= 2 for n in hits),
                stable=hits.count(3), never=hits.count(0), variable=hits.count(1) + hits.count(2),
                costUSD=float(total) if total is not None else None,
                costPerSuccess=float(total/passed) if total is not None and passed else None)


def gate(before, after, auto=False):
    quality = all(before[k][m] <= after[k][m] for k in ("overall", "high") for m in ("majority", "stable"))
    latency = after["latency"]["total"] * 5 <= before["latency"]["total"] * 6
    result = dict(quality=quality, latency=latency)
    old, new = (d["overall"]["costPerSuccess"] for d in (before, after))
    result["savingsFraction"] = 1 - new/old if old and new is not None else None
    if auto:
        result["preservesAndSaves"] = bool(quality and latency and old and new is not None and
                                            Decimal(str(new)) * 10 <= Decimal(str(old)) * 9)
    return result


def interval(paired, draws=10000):
    # Keep all repeats of a task and both arms together; group related fixes from one upstream.
    by_source = defaultdict(list)
    for left, right, cluster in paired:
        by_source[cluster].append(right - left)
    clusters = [(sum(values), len(values)) for values in by_source.values()]
    if not clusters:
        return None
    rng = random.Random(100_072)
    sampled = []
    for _ in range(draws):
        selected = rng.choices(clusters, k=len(clusters))
        sampled.append(sum(n for n, _ in selected) / sum(d for _, d in selected))
    sampled.sort()
    return [sampled[math.floor(draws*.025)], sampled[math.ceil(draws*.975)-1]]


def p95(values):
    values = sorted(v for v in values if v is not None)
    return values[math.ceil(len(values)*.95)-1] if values else None


def measurements(rows):
    metrics = [c["metrics"] for c in rows]
    traces = [t for m in metrics for t in m["traces"]]
    reported = [t["usage"] for t in traces if t.get("usage")]
    cached = [u for u in reported if u.get("cachedInput") is not None]
    hits = sum(u["cachedInput"] for u in cached)
    eligible = sum(u["input"] for u in cached)
    def total(key):
        return sum(u[key] for u in reported) if len(reported) == len(traces) else None
    def label(t):
        return t["model"] + " · " + t["effort"]
    failures = Counter(c["reason"] for c in rows if not c["passed"])
    upgrades = [c for c in rows if any(t.get("upgrade") for t in c["metrics"]["traces"])]
    return dict(requests=len(traces), tools=sum(m["toolCalls"] for m in metrics),
                duplicateTools=sum(m["duplicates"] for m in metrics), kinds=Counter(t.get("kind", "unknown") for t in traces),
                issues=Counter(t["issue"] for t in traces if t.get("issue")),
                repairs=(sum(sum(t.get("repairs", {}).values()) for t in traces)
                         if all(t.get("kind") for t in traces) else None),
                initialModel=Counter(label(m["traces"][0]) for m in metrics), requestsByModel=Counter(map(label, traces)),
                upgrades=len(upgrades), upgradePasses=sum(c["passed"] for c in upgrades), reusedRequests=0,
                failures=failures, input=total("input"), output=total("output"), missingUsage=len(traces)-len(reported),
                cacheKnown=len(cached), cachedInput=hits if cached else None, eligibleInput=eligible if cached else None,
                cacheRate=hits / eligible if eligible else None,
                latency=dict(total=p95(m["durationMs"] for m in metrics),
                             first=p95(m.get("firstTokenMs") for m in metrics),
                             firstCount=sum(m.get("firstTokenMs") is not None for m in metrics),
                             visible=p95(m.get("firstVisibleMs") for m in metrics),
                             model=p95(sum(t["durationMs"] for t in m["traces"]) for m in metrics),
                             command=None, approval=None))


def group_scores(cases, subset):
    outcomes = [[c["passed"] for c in cases[k]] for k in subset]
    return score(outcomes, [c["metrics"]["cost"] for k in subset for c in cases[k]])


def summarize(arm, tasks):
    rows = [case for key in tasks for case in arm[key]]
    high = [k for k, t in tasks.items() if t["risk"] == "high"]
    breakdown = {}
    for field in ("group", "language"):
        for name in sorted({t[field] for t in tasks.values()}):
            breakdown[name] = group_scores(arm, [k for k, t in tasks.items() if t[field] == name])
    return measurements(rows) | dict(overall=group_scores(arm, tasks), high=group_scores(arm, high), breakdown=breakdown)


def changes(left, right, tasks):
    def n(arm, key):
        return sum(row["passed"] for row in arm[key])
    result = {}
    for label, subset in (("overall", list(tasks)), ("high", [k for k in tasks if tasks[k]["risk"] == "high"])):
        for measure, metric in (("majority", lambda x: int(x >= 2)), ("stable", lambda x: int(x == 3)),
                                ("rate", lambda x: x/3)):
            pairs = [(metric(n(left, k)), metric(n(right, k)), tasks[k]["origin"].split("/pull/")[0]) for k in subset]
            result[label + "_" + measure] = dict(
                delta=sum(r-l for l, r, _ in pairs)/len(pairs), interval95=interval(pairs),
                lost=[k for k, (l, r, _) in zip(subset, pairs) if r < l],
                gained=[k for k, (l, r, _) in zip(subset, pairs) if r > l])
    return result


def combine(root, lock):
    if lock["blocks"] != schedule() or lock["tasks"] != inventory() or lock["campaign"] != root.name:
        raise ValueError("活动清单与执行协议不符")
    rows = {arm: defaultdict(list) for arm in ARMS}
    previous = {arm: {} for arm in ARMS}
    total, versions, fingerprints = Decimal(0), {}, []
    for n, block in enumerate(schedule()):
        file = report_path(root, n)
        report = validate_block(lock, n, file, remaining(Decimal(lock["budgetUSD"]), total))
        total += report["knownSpend"]
        receipt = json.loads((root / f"{n:02}.receipt.json").read_bytes())
        if receipt["digest"] != sha(file.read_bytes()) or Decimal(receipt["cumulativeUSD"]) != total:
            raise ValueError("报告摘要或费用流水不一致")
        fingerprints.append(receipt["digest"])
        if n % 2:
            validate_pair(report_path(root, n-1), file)
        suite = block["split"] or block["suite"]
        if versions.setdefault(suite, report["suiteVersion"]) != report["suiteVersion"]:
            raise ValueError("重复试次的评测器或题目已改变")
        arms = "AC" if block["build"] == "old" else "BD"
        for arm, run in zip(arms, report["runs"]):
            for case in run["cases"]:
                if block["split"]:
                    rows[arm][case["id"]].append(case)
                else:
                    previous[arm][suite + "/" + case["id"]] = case
    end = json.loads((root / "stopped.json").read_bytes())
    if end["completed"] != 12 or Decimal(end["settledBlocksUSD"]) != total or any(len(v) != 64 for v in previous.values()):
        raise ValueError("缺少区块或与账本不一致")
    return rows, previous, total, fingerprints


def conclusions(root, lock, rows, previous, total, fingerprints):
    tasks = {t["id"]: t for t in lock["tasks"]["release"]}
    groups = {arm: summarize(rows[arm], tasks) for arm in ARMS}
    old = {}
    for arm in ARMS:
        history = list(previous[arm].values())
        passed = sum(c["passed"] for c in history)
        cost = sum(c["metrics"]["cost"] for c in history)
        old[arm] = measurements(history) | dict(passed=passed, costUSD=float(cost), costPerSuccess=float(cost/passed) if passed else None)
    live = lock["mode"] == "live"
    diff = {}
    for before, after in CONTRASTS:
        result = gate(groups[before], groups[after], auto=before == "B")
        result["paired"] = changes(rows[before], rows[after], tasks)
        def history_hits(arm):
            return {key for key, value in previous[arm].items() if value["passed"]}
        result["regressions"] = sorted(history_hits(before) - history_hits(after))
        result["recovered"] = sorted(history_hits(after) - history_hits(before))
        diff[after + "-" + before] = result
    requests = sum(d["requests"] for bank in (groups, old) for d in bank.values())
    if requests > lock["maxRequests"]:
        raise ValueError("超过预注册的请求总数")
    account_delta = discrepancy = None
    if live:
        previous_usage = json.loads((root / "started.json").read_bytes())["accountUsage"]
        final_usage = json.loads((root / "account-end.json").read_bytes())["accountUsage"]
        account_delta = Decimal(final_usage) - Decimal(previous_usage)
        discrepancy = account_delta - total
    conditions = all(diff[k]["quality"] and diff[k]["latency"] for k in ("B-A", "D-C"))
    return dict(mode=lock["mode"], tasks=1120, requests=requests, costUSD=str(total), candidate=lock["artifacts"]["new"],
                accountDeltaUSD=str(account_delta) if live else None, accountDifferenceUSD=str(discrepancy) if live else None,
                manifest=sha((root / "manifest.json").read_bytes()), fingerprints=fingerprints,
                independent=groups, regression=old, differences=diff,
                measuredVersionGate=conditions if live else None,
                measuredAutoSavingsGate=diff["D-B"]["preservesAndSaves"] if live else None)


def table(rows, previous, tasks):
    import io
    out = io.StringIO()
    writer = csv.writer(out, lineterminator="\n")
    writer.writerow(["suite", "id", "group", "risk", "language", "trial", *[arm + "_" + name for arm in ARMS
                     for name in ("passed", "reason", "rounds", "total_ms", "usd", "initial", "effort", "upgrade")]])
    def columns(c):
        m = c["metrics"]
        traces = m["traces"]
        return [int(c["passed"]), c.get("reason", ""), m["rounds"], m["durationMs"], str(m["cost"]),
                traces[0]["model"], traces[0]["effort"], int(any(t.get("upgrade") for t in traces))]
    for k, c in previous["A"].items():
        writer.writerow([*k.split("/", 1), c["group"], "", "", 1, *[x for a in ARMS for x in columns(previous[a][k])]])
    for task in tasks:
        for trial in range(3):
            writer.writerow(["release", task["id"], task["group"], task["risk"], task["language"], trial + 1,
                             *[x for a in ARMS for x in columns(rows[a][task["id"]][trial])]])
    return out.getvalue()


def markdown(result):
    live = result["mode"] == "live"
    def money(n):
        return "未知" if n is None else f"{n:.8f}"
    def pct(n):
        return "未知" if n is None else f"{n:.2%}"
    def yes(v):
        return "通过" if v else "未通过"
    def items(names):
        return "、".join(f"`{x}`" for x in names) or "无"
    body = ["# CodeTwill 1.0 四组对照", "",
            ("真实模型结果只适用于本次冻结条件。" if live else
             "**纯离线演练。所有响应和计费均为模拟数据，不计作模型成绩、节省金额或发布依据。**"), "",
            f"本次共 {result['tasks']} 项作答、{result['requests']} 次模型请求，合计 {result['costUSD']} USD。", "",
            "A 与 B 为 0.6.0 和 1.0.0 的固定组，C 与 D 为相应版本的内置自动策略。"
            "两个版本均使用同一个服务及候选集。具体价格、模型、任务和构建见运行清单。", "",
            "## 历史回归", "", "|组|通过 / 64|请求|美元|美元 / 成功|端到端 P95 ms|", "|---|---:|---:|---:|---:|---:|"]
    for arm, r in result["regression"].items():
        body.append(f"|{arm}|{r['passed']}|{r['requests']}|{money(r['costUSD'])}|{money(r['costPerSuccess'])}|{r['latency']['total']}|")
    body += ["", "## 每题独立作答三次", "",
             "|组|范围|通过 / 作答|多数|稳定|全败|波动|美元|美元 / 成功|", "|---|---|---:|---:|---:|---:|---:|---:|---:|"]
    for arm, r in result["independent"].items():
        for name, s in (("整体", r["overall"]), ("高风险", r["high"]), *r["breakdown"].items()):
            body.append(f"|{arm}|{name}|{s['passed']}/{s['attempts']}|{s['majority']}/{s['tasks']}|{s['stable']}|"
                        f"{s['never']}|{s['variable']}|{money(s['costUSD'])}|{money(s['costPerSuccess'])}|")
    body += ["", "## 请求、稳定性和耗时", "", "耗时为独立任务 P95 毫秒。首段按收到模型内容计，"
             "模型耗时为各轮等待之和，端到端从任务启动至返回，不含外部判分。"
             "本批外部统一评分，无 IDE 命令或人工确认耗时。首段和缓存只统计有相关记录的请求或任务。", "",
             "未分类表示该版本没有记录逐次请求用途，不能推断各类请求或本地修复为零。", "",
             "|组|请求|工具 / 去重|未分类|上下文|纠错|扩容|换模任务|摘要|本地修复|首段|模型|端到端|",
             "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for arm, r in result["independent"].items():
        k, t = r["kinds"], r["latency"]
        unknown = k.get("unknown", 0)
        context, correction, expand, summary = ["未记录" if unknown else k.get(kind, 0)
                                                for kind in ("CONTEXT", "CORRECTION", "EXPAND", "SUMMARY")]
        repairs = r["repairs"] if r["repairs"] is not None else "未记录"
        first = t["first"] if t["first"] is not None else "未记录"
        body.append(f"|{arm}|{r['requests']}|{r['tools']} / {r['duplicateTools']}|{unknown}|{context}|{correction}|"
                    f"{expand}|{r['upgrades']}|{summary}|{repairs}|{first}|{t['model']}|{t['total']}|")
    body += ["", "|组|输入 / 输出 Token|有缓存字段的请求|缓存 Token 占比|首选模型与强度（任务数）|", "|---|---:|---:|---:|---|"]
    for arm, r in result["independent"].items():
        choices = "、".join(f"{k}（{v}）" for k, v in sorted(r["initialModel"].items()))
        body.append(f"|{arm}|{r['input']} / {r['output']}|{r['cacheKnown']} / {r['requests']}|{pct(r['cacheRate'])}|{choices}|")
    body += ["", "## 配对结果", "", "以下百分点差取后版本或自动组减参照组。按来源聚类，题内三次一起重采样 10,000 次，"
             "给出双侧 95% 百分位区间。多数为至少两次成功，稳定为三次全过，波动为一或两次成功。"
             "质量门槛同时比较整体和高风险的多数及稳定数。延迟门槛为端到端 P95 至多 1.2 倍。", ""]
    for pair, d in result["differences"].items():
        body += [f"### {pair}", "", f"质量{yes(d['quality'])}，延迟{yes(d['latency'])}。"
                 f"每次成功费用降幅为 {pct(d['savingsFraction'])}，计算时包含失败任务的全部开销。", ""]
        for key, v in d["paired"].items():
            lo, hi = v["interval95"]
            body.append(f"- {key} 变化 {v['delta']*100:+.2f} 个百分点，区间 [{lo*100:+.2f}, {hi*100:+.2f}]。")
        body += ["", f"历史题退步 {items(d['regressions'])}。新增通过 {items(d['recovered'])}。",
                 f"独立题多数退步 {items(d['paired']['overall_majority']['lost'])}。稳定性退步 {items(d['paired']['overall_stable']['lost'])}。", ""]
    if live:
        body += [f"实测版本门槛{yes(result['measuredVersionGate'])}。自动策略保质且每次成功费用至少降 10% 的门槛"
                 f"{yes(result['measuredAutoSavingsGate'])}。密钥累计增量 {result['accountDeltaUSD']} USD，"
                 f"与本批相差 {result['accountDifferenceUSD']} USD。差额可能包含其他调用或账单延迟，不自动归因。", ""]
    body += ["没有分叉复用首次失败请求，不能把整体变化归因于单次自动升级。"
             "本地合成项目测的是插件在统一受控条件下的表现，不表示在完整上游工程中修复了同一缺陷。", ""]
    return "\n".join(body)


def publish(root, lock):
    rows, previous, total, fingerprints = combine(root, lock)
    result = conclusions(root, lock, rows, previous, total, fingerprints)
    dest = root / "report"
    dest.mkdir(exist_ok=True)
    def emit(filename, data):
        target = dest / filename
        if target.exists():
            if target.read_bytes() != data:
                raise ValueError("已有不一致的报告，保留原件")
        else:
            with target.open("xb") as f:
                f.write(data)
    emit("manifest.json", (root / "manifest.json").read_bytes())
    emit("paired.csv", table(rows, previous, lock["tasks"]["release"]).encode())
    emit("summary.json", (json.dumps(result, ensure_ascii=False, sort_keys=True, indent=2, allow_nan=False)+"\n").encode())
    emit("README.md", markdown(result).encode())
    for n in range(len(fingerprints)):
        emit(f"{n:02}.json.gz", gzip.compress(report_path(root, n).read_bytes(), mtime=0))
    print("完整报告", dest, result["mode"], result["requests"], "requests", flush=True)
