"""Paired analysis for one frozen account catalog. Never promote pilot, holdout or mock data."""
from collections import Counter, defaultdict
from decimal import Decimal
from math import ceil
from random import Random
import json

BEFORE_SHA = "95d7f4c40760ddf7b9417f3991bc1ec3baddae6ad7d0e0293f3f59f521f74a57"
ALLOWED = {"TOOL_BATCH", "TOOL_ARGUMENTS", "EDIT_FORMAT", "EDIT_ANCHOR", "JAVA_DIAGNOSTIC", "PYTHON_IMPORT"}
MODEL_OUTCOMES = {"completed", "proposed", "no_edits", "output_limit", "invalid_tool", "invalid_proposal",
                  "invalid_response", "missing_source", "invalid_citation", "missing_references",
                  "round_limit", "no_progress"}


def interruption(report):
    if report.get("stopReason"):
        return report["stopReason"]
    for run in report["runs"]:
        for case in run["cases"]:
            m = case["metrics"]
            traces = m["traces"]
            if (not traces or case.get("reason") == "timeout" or
                    any(t.get("issue") in ("STREAM_ERROR", "STREAM_INCOMPLETE") for t in traces)):
                return "存在服务中断或环境错误"
            # A billed final response with no text is a failed model attempt.
            if (m["outcome"] == "request_error" and not case["passed"] and m.get("cost") is not None
                    and traces[-1].get("issue") == "EMPTY_RESPONSE"):
                continue
            if m["outcome"] not in MODEL_OUTCOMES:
                return "存在服务中断、取消或环境错误"


def matches_split(report):
    from pathlib import Path
    import sys
    sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tests/eval"))
    from routing_suite import cases
    required = {t["id"]: t for t in cases.values() if t["split"] == report["split"]}
    if len(required) != 72 or len(report["planned"]) != 72 or set(report["planned"]) != required.keys():
        return False
    expected = {(key, i) for key in required for i in range(1, report["repeat"] + 1)}
    for run in report["runs"]:
        rows = run["cases"]
        if len(rows) != len(expected) or {(c["id"], c["trial"]) for c in rows} != expected:
            return False
        if any(c[k] != required[c["id"]][k] for c in rows for k in ("risk", "group", "language", "family")):
            return False
    return True


def validate_route(run, metrics, pool):
    traces = metrics["traces"]
    if len(traces) != metrics["rounds"] or len(traces) > 6:
        raise ValueError("请求轮次不合规")
    changed = False
    for i, trace in enumerate(traces):
        model = trace["model"]
        if model not in pool or (run["strategy"] == "fixed" and
                                 (model != run["model"] or trace["effort"].lower() != run["effort"])):
            raise ValueError("模型不在候选范围或固定配置被覆盖")
        issue = trace.get("upgrade")
        if bool(issue) != bool(i and model != traces[i - 1]["model"]):
            raise ValueError("切换记录与实际模型不符")
        if issue:
            if (changed or issue not in ALLOWED or run["strategy"] not in ("adaptive", "before", "immediate", "delayed") or metrics["risk"] != "HIGH"
                    or traces[i - 1].get("issue") != issue
                    or metrics.get("firstVisibleMs", float("inf")) < trace["offsetMs"]):
                raise ValueError("切换不符合安全条件")
            changed = True


def p95(samples):
    v = sorted(x for x in samples if x is not None)
    return v[ceil(len(v) * .95) - 1] if v else None


def aggregate(cases, repeat):
    groups = defaultdict(list)
    for c in cases:
        groups[c["id"]].append(c)
    wins = {k: sum(c["passed"] for c in rows) for k, rows in groups.items()}
    high = {k for k, rows in groups.items() if rows[0]["risk"] == "high"}
    majority = {k for k, n in wins.items() if n > repeat / 2}
    stable = {k for k, n in wins.items() if n == repeat} if repeat >= 3 else None
    metrics = [c["metrics"] for c in cases]
    complete = all(len(rows) == repeat for rows in groups.values())
    successes = sum(wins.values())
    costs = [m.get("cost") for m in metrics]
    total = sum(costs, Decimal(0)) if costs and None not in costs and complete else None
    return dict(majority=majority, highMajority=majority & high, stable=stable,
                highStable=stable & high if stable is not None else None,
                successes=successes, highSuccesses=sum(wins[k] for k in high), failed=sum(n == 0 for n in wins.values()), total=total,
                unit=total / successes if successes and total is not None else None,
                p95=p95(m["durationMs"] for m in metrics),
                successMs=p95(c["metrics"]["durationMs"] for c in cases if c["passed"]),
                token=p95(m.get("firstTokenMs") for m in metrics),
                visible=p95(m.get("firstVisibleMs") for m in metrics))


def accept(old, new, savings_only=False):
    return (old["stable"] is not None and new["stable"] is not None and old["unit"] is not None
            and old["unit"] > 0 and new["unit"] is not None and new["p95"] <= old["p95"] * 1.2
            and all(new[k] >= old[k] for k in ("successes", "highSuccesses"))
            and all(len(new[k]) >= len(old[k]) for k in ("majority", "stable", "highMajority", "highStable"))
            and (new["unit"] <= old["unit"] * Decimal("0.90") or
                 (not savings_only and len(new["highMajority"]) >= len(old["highMajority"]) + 2 and
                  new["unit"] <= old["unit"] * Decimal("1.10"))))


def paired(old, new, cases):
    """Resample whole families, keeping all repetitions of the same item together."""
    plus, minus = new["majority"] - old["majority"], old["majority"] - new["majority"]
    by_family = defaultdict(int)
    for key, family in {(c["id"], c["family"]) for c in cases}:
        by_family[family] += (key in plus) - (key in minus)
    rng = Random(53)
    values = sorted(by_family.values())
    draws = sorted(sum(rng.choices(values, k=len(values))) for _ in range(2000))
    return plus, minus, (draws[49], draws[1949])


def matrix_freeze(report):
    from eval import MATRIX_BASES, valid_levels
    matrix = report["matrix"]
    models = [m["id"] for m in report["catalog"]]
    runs = report["runs"]
    if (report["backend"] not in MATRIX_BASES or report["base"] != MATRIX_BASES[report["backend"]]
            or report["repeat"] != 3 or not valid_levels(matrix, models)
            or any(not set(matrix[m["id"]]) <= {x.lower() for x in m["efforts"]} for m in report["catalog"])
            or any(r["strategy"] != "fixed" for r in runs)
            or sorted((r["model"], r["effort"]) for r in runs) != sorted((m, x) for m in models for x in matrix[m])):
        raise ValueError("开发卷模型与档位组合不完整")
    # Choose on development only. Resolve quality ties using cost, then latency.
    def rank(run):
        a = aggregate(run["cases"], 3)
        return (-len(a["majority"]), -len(a["stable"]), -len(a["highMajority"]), -len(a["highStable"]),
                -a["successes"], -a["highSuccesses"], a["unit"] if a["unit"] is not None else Decimal("Infinity"),
                a["p95"], run["model"], run["effort"])
    selected = {m: min((r for r in runs if r["model"] == m), key=rank)["effort"] for m in models}
    return dict(effort="matrix", matrix=matrix, selected=selected, best=min(runs, key=rank)["model"], ide=report["ide"])


def evidence(report):
    if report["mode"] != "live" or report["split"] != "dev" or interruption(report):
        raise ValueError("仅完整真实开发卷可校准")
    trials = report["repeat"]
    if (trials not in (1, 3) or not matches_split(report)
            or report["maxRounds"] != 6 or report["evidenceVersion"] != "bundled"):
        raise ValueError("需要完整 72 道开发题、1 或 3 轮复测及标准配置")
    backend = {"openai": "compatible"}.get(report["backend"], report["backend"])
    profiles = []
    for run in report["runs"]:
        if run["strategy"] != "fixed":
            continue
        rows = defaultdict(list)
        for c in run["cases"]:
            m = c["metrics"]
            validate_route(run, m, {x["id"] for x in report["catalog"]})
            if m.get("cost") is None or any(t["effort"].lower() != run["effort"] for t in m["traces"]):
                raise ValueError("费用缺失或推理档位不一致")
            rows[c["group"]].append(c)
        for kind, items in rows.items():
            if len(items) != 12 * trials or len({c["id"] for c in items}) != 12:
                raise ValueError("同类样本不完整")
            stats = aggregate(items, trials)
            usages = [t.get("usage") for c in items for t in c["metrics"]["traces"]]
            issues = Counter(i for c in items for i in {t["issue"] for t in c["metrics"]["traces"] if "issue" in t})
            profiles.append(dict(backend=backend, base=report["base"], model=run["model"], effort=run["effort"],
                                 kind=kind, passed=len(stats["majority"]), stable=len(stats["stable"] or ()),
                                 count=12, trials=trials, successes=stats["successes"], latencyMs=stats["p95"],
                                 issues=issues, usages=usages if None not in usages else []))
    if len({r["model"] for r in profiles}) < 2:
        raise ValueError("可比较的固定模型少于两个")
    if {r["model"] for r in profiles} != {m["id"] for m in report["catalog"]}:
        raise ValueError("每个候选都须完成固定模型测试")
    efforts = {p["effort"] for p in profiles}
    freeze = {k: report[k] for k in ("backend", "base", "protocol", "pluginSha256", "maxRounds", "catalog")}
    if "matrix" in report:
        freeze.update(matrix_freeze(report))
    elif len(efforts) != 1:
        raise ValueError("同批推理档位不一致")
    else:
        freeze["effort"] = efforts.pop()
    return dict(version=1, split="dev", suite=report["suiteVersion"], freeze=freeze, profiles=profiles)


def render(report):
    repeat, unit = report["repeat"], report["currency"]
    stop = interruption(report)
    complete = not stop
    pool = {row["id"] for row in report["catalog"]}
    raw, stats = {}, {}
    fixed_names = set()
    labels = {}
    details = []
    live = report["mode"] == "live"
    lines = ["# CodeTwill 路由评测", "",
             f'{report["backend"]} · {report["split"]} · {len(report["planned"])} 题 × {repeat} 次 · {unit}',
             "真实模型请求" if live else "**离线模拟**　响应、用量和费用均为脚本构造，仅验证流程。",
             "", "多数通过按每题过半计，稳定通过要求至少三次且全部成功。费用包含失败和纠错。",
             "", "|组别|成功次数|多数通过|稳定通过|高风险多数 / 稳定|总费用|每次成功|耗时 P95 毫秒|",
             "|---|---:|---:|---:|---:|---:|---:|---:|"]
    if not complete:
        lines.insert(3, f'**批次未完成**　{stop}，只列已记录结果。')

    def money(value):
        return f"{value:.6f}" if value is not None else "未知"

    def count(items):
        return len(items) if items is not None else "—"

    for run in report["runs"]:
        cases = run["cases"]
        strategy = run["strategy"]
        name = run["model"] if strategy == "fixed" else strategy
        if strategy == "fixed":
            if "matrix" in report:
                if run["effort"] not in report["matrix"].get(name, []):
                    raise ValueError("固定档位与计划不一致")
                name += " @" + run["effort"]
            fixed_names.add(name)
        if name in raw or strategy not in ("legacy", "risk", "adaptive", "fixed", "before", "before_risk"):
            raise ValueError("策略重复或未知")
        raw[name] = {(c["id"], c["trial"]): c for c in cases}
        for c in cases:
            metrics = c["metrics"]
            validate_route(run, metrics, pool)
            amounts = [t.get("charge", {}).get("amount") for t in metrics["traces"]]
            if metrics["rounds"] > report["maxRounds"] or any(
                    value is not None and value < 0 for value in amounts):
                raise ValueError("超出轮次或费用无效")
            if (metrics.get("cost") is not None and
                    (not amounts or None in amounts or abs(metrics["cost"] - sum(amounts)) > Decimal("1e-12"))):
                raise ValueError("任务费用与分轮费用不一致")
            label = (c["risk"], c["group"], c["family"], c["language"])
            if c["risk"] not in ("low", "medium", "high") or labels.setdefault(c["id"], label) != label:
                raise ValueError("题目标签不一致")
        if not cases:
            continue
        a = stats[name] = aggregate(cases, repeat)
        lines.append(f'|{name}|{a["successes"]}/{len(cases)}|{len(a["majority"])}|{count(a["stable"])}|'
                     f'{len(a["highMajority"])} / {count(a["highStable"])}|{money(a["total"])}|'
                     f'{money(a["unit"] if complete else None)}|{a["p95"]}|')
        traces = [t for c in cases for t in c["metrics"]["traces"]]
        charged = defaultdict(Decimal)
        for t in traces:
            if "charge" in t:
                if t["charge"]["currency"] != unit:
                    raise ValueError("轮次币种不一致")
                charged[t["charge"]["source"]] += t["charge"]["amount"]
        sources = "，".join(f"{k} {money(v)}" for k, v in charged.items()) or "未知"
        missing = sum("charge" not in t for t in traces)
        failed = [c for c in cases if not c["passed"]]
        kinds = sorted({c["group"] for c in cases})
        details += [f"## {name}", "",
                    f'{len(traces)} 次请求，{sum(len(t["tools"]) for t in traces)} 次工具调用。费用来源 {sources}，{missing} 轮未知。',
                    f'P95 毫秒　首个 Token {a["token"]}，首段正文 {a["visible"]}，成功总耗时 {a["successMs"]}。',
                    f'全部失败 {a["failed"]} 题。', "",
                    "|任务类型|成功次数|费用|", "|---|---:|---:|"]
        for group in kinds:
            subset = [c for c in cases if c["group"] == group]
            summary = aggregate(subset, repeat)
            details.append(f'|{group}|{summary["successes"]}/{len(subset)}|{money(summary["total"])}|')
        if failed:
            details.extend(["", "失败记录", ""])
            for c in failed:
                issues = "、".join(t["issue"] for t in c["metrics"]["traces"] if t.get("issue"))
                details.append(f'- {c["id"]} 第 {c["trial"]} 次　{c["reason"]} {issues}')
        details.append("")
    lines.append("")
    fixed = {run["model"] for run in report["runs"] if run["strategy"] == "fixed"}
    blind = report["split"] == "blind"
    paired_version = blind and report.get("baselineVersion") == BEFORE_SHA and {"before", "before_risk"} <= stats.keys()
    comparable = (complete and live and (report["split"] == "holdout" or paired_version) and repeat == 3 and matches_split(report)
                  and len(pool) >= 2 and {"legacy", "risk", "adaptive"} <= stats.keys()
                  and fixed == pool and len(fixed_names) == len(pool) and report["maxRounds"] == 6
                  and report.get("evidenceVersion") not in (None, "bundled")
                  and all(a["unit"] is not None for a in stats.values()))
    if not comparable:
        lines += ["未满足完整实测对照条件，不能据此认定自动路由收益。", ""]
    if complete and live and report["split"] == "pilot" and len(labels) == 24 and len(stats) == len(pool):
        total = [a["total"] for a in stats.values()]
        if None not in total:
            spend = sum(total)
            lines += [f"本轮合计 {money(spend)} {unit}。"]
            if report.get("budget") is not None:
                lines += [f'原预算剩余 {money(report["budget"] - spend)} {unit}，不会自动继续调用。']
            lines += [f'按每类平均用量估算，剩余 48 题各一次约 {money(spend * 2 / repeat)} {unit}，'
                      f'最多 {48 * len(pool) * report["maxRounds"]} 次模型请求。实际账单随输入、输出和价格浮动。', ""]
    if complete and {"legacy", "risk", "adaptive"} <= stats.keys():
        variants = [("risk", "adaptive")]
        if paired_version:
            variants.append(("before_risk", "before"))
        for plain, enabled in variants:
            for key, c in raw[plain].items():
                first = c["metrics"]["traces"]
                other = raw[enabled][key]["metrics"]["traces"]
                if first and other and any(first[0][k] != other[0][k] for k in ("model", "effort")):
                    raise ValueError("同版升级对照的初选模型或档位不一致")
        pairs = [("legacy", "adaptive"), *variants]
        if paired_version:
            pairs += [("before", "adaptive"), ("before_risk", "risk")]
        for key, candidate in pairs:
            a, b = stats[key], stats[candidate]
            plus, minus, ci = paired(a, b, raw[key].values())
            delta = money(b["total"] - a["total"]) if None not in (a["total"], b["total"]) else "未知"
            lines += [f"{key} → {candidate}　多数通过净增 {len(plus)-len(minus)} 题，按题族重采样 95% 区间 {ci}，费用差 {delta}。",
                      "新增通过　" + ("、".join(sorted(plus)) or "无"), "退步　" + ("、".join(sorted(minus)) or "无"), ""]
        switched = {k for k, c in raw["adaptive"].items() if any(t.get("upgrade") for t in c["metrics"]["traces"])}
        wins = sum(raw["adaptive"][k]["passed"] for k in switched)
        lost = sum(raw["risk"][k]["passed"] and not raw["adaptive"][k]["passed"] for k in switched)
        lines += [f'未切换 {len(raw["adaptive"])-len(switched)} 次，切换后通过 {wins} 次，失败 {len(switched)-wins} 次，其中对照组通过 {lost} 次。',
                  "升级效果未验证。独立生成的结果无法单独证明切换挽回了某题。", ""]
        if comparable:
            new = stats["adaptive"]
            dominates = any(a["unit"] <= new["unit"] and a["p95"] <= new["p95"] and
                            all(len(a[k]) >= len(new[k]) for k in ("majority", "stable", "highMajority", "highStable"))
                            for name, a in stats.items() if name in fixed_names)
            reference = "before" if blind else "legacy"
            passed = accept(stats[reference], new, savings_only=blind or "matrix" in report) and not dominates
            lines.append("达到数值门槛，仍需逐题复核退步与安全检查。" if passed else "未达到启用新策略的门槛或固定配置已占优。")
            lines.append("")
    lines += details + ["## 运行版本", ""]
    lines += [f"- {k}　{report[k]}" for k in ("suiteVersion", "pluginSha256", "pricingVersion", "evidenceVersion")]
    return "\n".join(lines) + "\n"


def compare(reports, args):
    first = reports[0]
    fields = ("mode", "split", "suiteVersion", "pluginSha256", "backend", "base", "currency", "pricingVersion",
              "evidenceVersion", "catalog", "repeat", "maxRounds", "planned", "ide")
    for r in reports[1:]:
        if (any(first[k] != r[k] for k in fields) or first.get("matrix") != r.get("matrix")
                or first.get("stopReason") or r.get("stopReason")):
            raise ValueError("服务、版本、题集、目录或价格不一致，或批次已中断")
    data = dict(first, runs=[run for r in reports for run in r["runs"]])
    if first["split"] == "paired" and first["mode"] == "live":
        if len(reports) != 1 or args.profiles_out or args.fail_on_cost_regression or args.fail_on_regression:
            raise ValueError("同源对照仅可单批复核，不能生成校准数据或发布判定")
        from paired_report import render_paired
        text = render_paired(data)
    else:
        text = render(data)
    if args.profiles_out:
        stats = evidence(data)
        with args.profiles_out.open("x") as dest:
            json.dump(stats, dest, default=float, ensure_ascii=False, separators=(",", ":"))
    if args.markdown:
        with args.markdown.open("x", encoding="utf-8") as out:
            out.write(text)
        print("Markdown", args.markdown)
    else:
        print(text, end="")
    if interruption(data):
        return 3
    old, *rest = (run["cases"] for run in data["runs"])
    baseline = {(c["id"], c["trial"]) for c in old if c["passed"]}
    for cases in rest:
        if args.fail_on_regression and any(not c["passed"] and (c["id"], c["trial"]) in baseline for c in cases):
            return 1
        if args.fail_on_cost_regression:
            before, after = [aggregate(items, data["repeat"])["unit"] for items in (old, cases)]
            if None in (before, after):
                return 3
            if after > before:
                return 1
    return 0
