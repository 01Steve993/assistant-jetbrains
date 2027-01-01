"""Compare the same CodeTwill tasks. Separate real inference from scripted replay."""
import argparse
import json
import math
import re
from collections import Counter
from decimal import Decimal
from pathlib import Path
from statistics import mean, median


def label(value):
    if not isinstance(value, str) or not re.fullmatch(r"[~a-zA-Z0-9_./:+-]{1,160}", value):
        raise ValueError("报告包含无效标识")
    return value


def read_report(path):
    report = json.loads(path.read_text(encoding="utf-8"), parse_float=Decimal)
    if report["mode"] not in ("live", "offline") or not report["suiteVersion"]:
        raise ValueError("报告缺少评测模式或题集版本")
    runs = report["runs"] if "runs" in report else [report]
    planned = report["planned"] if "planned" in report else [c["id"] for c in report["cases"]]
    repeat = report.get("repeat", 1)
    if (not runs or not planned or len(set(planned)) != len(planned) or type(repeat) is not int
            or repeat not in range(1, 101) or report.get("currency", "USD") not in ("CNY", "USD")):
        raise ValueError("题集、重复次数或币种无效")
    if type(report["maxRounds"]) is not int or report["maxRounds"] not in range(1, 7):
        raise ValueError("无效轮次")
    label(report["pluginSha256"])
    label(report["backend"])
    if report.get("stopReason"):
        label(report["stopReason"])
    for field in ("budget", "knownSpend"):
        value = report.get(field)
        if value is not None and (type(value) not in (int, Decimal) or value < 0):
            raise ValueError("无效的预算信息")
    paired = report.get("split") == "paired" and report["mode"] == "live"
    expected = {(label(key), n) for key in planned for n in range(1, repeat * (3 if paired else 1) + 1)}
    names = set()
    for run in runs:
        name = label(run["model"])
        if "matrix" in report:
            name = (name, label(run["effort"]))
        if name in names:
            raise ValueError("报告包含重复模型")
        names.add(name)
        label(run["effort"])
        seen = set()
        for case in run["cases"]:
            key = case["id"], case.get("trial", 1)
            if key not in expected or key in seen or type(case["passed"]) is not bool:
                raise ValueError("题号重复或判分无效")
            seen.add(key)
            label(case.get("group", "task"))
            if not case["passed"]:
                label(case["reason"])
            if (report.get("split") == "release" and case["passed"] and
                    case.get("group") in {"fix", "refactor", "style", "recovery"} and
                    (not isinstance(case.get("checks"), dict) or "behavior" not in case["checks"])):
                raise ValueError("验收编辑缺少功能判分证据")
            if "checks" in case and case["checks"] != {} and (
                    "split" not in report or "behavior" in case["checks"]):
                checks = case["checks"]
                if (not isinstance(checks, dict) or type(checks.get("behavior")) is not bool or
                        not isinstance(checks.get("missed"), list) or
                        case["passed"] != (checks["behavior"] and not checks["missed"])):
                    raise ValueError("功能与风格判分不一致")
                for rule in checks["missed"]:
                    label(rule)
            m = case["metrics"]
            label(m["outcome"])
            for field in ("rounds", "toolCalls", "durationMs", "firstTokenMs", "inputTokens", "outputTokens"):
                if field in ("firstTokenMs", "inputTokens", "outputTokens") and m.get(field) is None:
                    continue
                if type(m[field]) is not int or m[field] < 0:
                    raise ValueError("无效指标 " + field)
            if "traces" in m:
                if len(m["traces"]) != m["rounds"]:
                    raise ValueError("模型轮次与明细不符")
                for trace in m["traces"]:
                    usage = trace.get("usage")
                    if usage is None:
                        continue
                    hits = usage.get("cachedInput")
                    if (type(usage["input"]) is not int or usage["input"] < 0 or
                            hits is not None and (type(hits) is not int or not 0 <= hits <= usage["input"])):
                        raise ValueError("缓存命中数据无效")
                results = [t["succeeded"] for trace in m["traces"] for t in trace["tools"]]
                if len(results) != m["toolCalls"] or any(type(ok) is not bool for ok in results):
                    raise ValueError("工具调用记录与汇总不符")
            cost = m.get("cost")
            if cost is not None and (type(cost) not in (int, Decimal) or cost < 0 or
                                     m.get("currency", "USD") != report.get("currency", "USD")):
                raise ValueError("费用或币种无效")
        if not paired and not report.get("stopReason") and seen != expected:
            raise ValueError("未完成应测题目")
    return report, runs, expected


def release_pair(reports):
    """Validate two distinct builds, each running one fixed arm and the actual automatic policy."""
    if len(reports) != 2:
        raise ValueError("需要基线和候选版本各一份报告")
    old, new = reports
    for key in ("pluginSha256", "zipSha256"):
        if old[key] == new[key] or not all(re.fullmatch("[a-f0-9]{64}", r[key]) for r in reports):
            raise ValueError("缺少两份独立构建的指纹")
    for key in ("suite", "suiteVersion", "planned", "repeat", "maxRounds", "mode", "backend", "ide", "currency",
                "base", "catalog", "pricingVersion"):
        if old[key] != new[key]:
            raise ValueError(f"两版 {key} 不一致")
    for report in reports:
        live = report["mode"] == "live"
        models = [item["id"] for item in report["catalog"]]
        if (report.get("stopReason") or len(set(models)) < 2 or len(set(models)) != len(models)
                or report["backend"] != ("openrouter" if live else "scripted")
                or report["evidenceVersion"] != "bundled" or report["currency"] != "USD"):
            raise ValueError("中断、模拟混入或候选池不完整")
        groups = [(r["strategy"], r["model"], r["effort"]) for r in report["runs"]]
        if groups != [("fixed", models[0], "default"), ("adaptive", "auto-adaptive", "auto")]:
            raise ValueError("固定与自动策略不匹配")
        expected = {(key, trial) for key in report["planned"] for trial in range(1, report["repeat"] + 1)}
        spend = 0
        for run in report["runs"]:
            auto = run["strategy"] == "adaptive"
            if (not expected or len(run["cases"]) != len(expected)
                    or {(c["id"], c["trial"]) for c in run["cases"]} != expected):
                raise ValueError("缺失或重复的版本、题目或试次")
            for case in run["cases"]:
                m = case["metrics"]
                if (m["routed"] is not auto or not m["rounds"] or m["rounds"] != len(m["traces"])
                        or auto and not m.get("routeReason")):
                    raise ValueError("缺少实际路由或请求明细")
                cost = 0
                for trace in m["traces"]:
                    charge = trace.get("charge")
                    if (trace["model"] not in models or not trace.get("effort")
                            or not auto and (trace["model"] != models[0] or trace["effort"] != "DEFAULT")):
                        raise ValueError("模型或思考强度与对照条件不符")
                    if (not charge or charge["currency"] != "USD" or charge["amount"] < 0
                            or live and charge["source"] != "reported"):
                        raise ValueError("缺少可信的逐轮计费")
                    cost += charge["amount"]
                if m.get("cost") != cost:
                    raise ValueError("逐轮及任务费用不符")
                spend += cost
        if live and report.get("knownSpend") != spend:
            raise ValueError("任务与批次费用不符")


def cost_per_success(run):
    passed = sum(c["passed"] for c in run["cases"])
    costs = [c["metrics"].get("cost") for c in run["cases"]]
    if not passed or None in costs:
        return None
    return sum(costs, Decimal(0)) / passed


def cache_summary(metrics):
    rounds = sum(m["rounds"] for m in metrics)
    measured = [t["usage"] for m in metrics for t in m.get("traces", [])
                if t.get("usage") and t["usage"].get("cachedInput") is not None]
    coverage = f"命中用量覆盖 {len(measured)}/{rounds} 轮"
    total = sum(u["input"] for u in measured)
    if not total or len(measured) != rounds:
        return f"{coverage} · 整体命中率未知"
    hits = sum(u["cachedInput"] for u in measured)
    return f"{coverage} · 命中 {hits} · 未命中 {total - hits} · 输入命中率 {hits / total:.2%}"


def summary(report, run, total, number):
    cases = run["cases"]
    title = f"{number}. {report['backend']} / {run['model']} · {run['effort']} · {report['maxRounds']} 轮上限"
    size = len(cases)
    if not size:
        return f"| {title} | 0/{total} | 未执行 | — | — | — | — | — | — |", []
    passed = sum(c["passed"] for c in cases)
    metrics = [c["metrics"] for c in cases]
    timed = [m["firstTokenMs"] for m in metrics if m.get("firstTokenMs") is not None]
    durations = sorted(m["durationMs"] for m in metrics)
    costs = [m["cost"] for m in metrics if m.get("cost") is not None]
    used = [m for m in metrics if m.get("inputTokens") is not None and m.get("outputTokens") is not None]
    tokens = f"{sum(m['inputTokens'] for m in used)} / {sum(m['outputTokens'] for m in used)}" if len(used) == size else "未知"
    currency = report.get("currency", "USD")

    def money(divisor):
        if len(costs) != size or not divisor:
            return "未知"
        value = sum(costs, Decimal(0)) / divisor
        return f"{currency} " + ("<0.00000001" if 0 < value < Decimal("1e-8") else f"{value:.8f}")

    latency = f"{median(timed):.1f}" if timed else "未知"
    score = (f"{passed}/{size} ({passed / size:.1%})" if size == total and not report.get("stopReason")
             else f"通过 {passed}，批次未完成")
    row = (f"| {title} | {size}/{total} | {score} | {mean(m['rounds'] for m in metrics):.2f} | "
           f"{mean(m['toolCalls'] for m in metrics):.2f} | {latency} | {durations[math.ceil(size * .95) - 1]} | "
           f"{money(size)} | {money(passed)} |")
    labels = {"reported": "服务商报告", "catalog": "目录估算", "reference": "参考估算",
              "manual": "手动单价估算", "mixed": "含估算"}
    provenance = Counter(labels.get(m.get("costSource"), "未知") for m in metrics)
    sources = "、".join(f"{name} {count}" for name, count in provenance.items())
    details = [f"## {title}", "", f"插件 {report['pluginSha256'][:12]} · 首段覆盖 {len(timed)}/{size} · 平均耗时 {mean(durations):.1f} ms",
               f"总输入 / 输出 Token {tokens}（{len(used)}/{size}） · 总费用 {money(1)}（{len(costs)}/{size}） · {sources}", ""]
    details.extend([cache_summary(metrics), ""])
    if all("traces" in m for m in metrics):
        results = [t["succeeded"] for m in metrics for trace in m["traces"] for t in trace["tools"]]
        if results:
            details += [f"工具执行成功 {sum(results)}/{len(results)}（{sum(results) / len(results):.1%}）", ""]
    stops = {"budget_limit", "price_unknown", "cost_unknown"}
    graded = [c for c in cases if c["metrics"]["outcome"] not in stops]
    groups = Counter(c.get("group", "task") for c in graded)
    success = Counter(c.get("group", "task") for c in graded if c["passed"])
    if groups:
        details += [" · ".join(f"{name} {success[name]}/{count}" for name, count in groups.items()), ""]
    if groups["style"]:
        checked = [c["checks"] for c in graded if c.get("group") == "style" and c.get("checks")]
        functional = sum(item["behavior"] for item in checked)
        details += [f"同包风格卷共 {groups['style']} 题，{len(checked)} 份提案进入隔离检查。"
                    f"功能通过 {functional} 题，同时符合风格 {success['style']} 题。", ""]
    details += ["| 题号 | 第几次 | 判分 | 结束原因 | 轮次 | 工具调用 | 耗时 ms |", "| --- | --- | --- | --- | --- | --- | --- |"]
    for c, m in zip(cases, metrics):
        verdict = "通过" if c["passed"] else c["reason"]
        if c.get("checks", {}).get("missed"):
            verdict += " · 未满足 " + "、".join(c["checks"]["missed"])
        if m["outcome"] in stops:
            verdict = "预算中止"
        details.append(f"| {c['id']} | {c.get('trial', 1)} | {verdict} | {m['outcome']} | {m['rounds']} | {m['toolCalls']} | {m['durationMs']} |")
    return row, details + [""]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reports", nargs="+", type=Path)
    parser.add_argument("--markdown", type=Path, help="另存不覆盖的 Markdown 对比报告")
    parser.add_argument("--fail-on-regression", action="store_true", help="首组通过的任一题后续失败时返回 1")
    parser.add_argument("--fail-on-cost-regression", action="store_true", help="相同配置下每次成功成本上升时返回 1，用量不足以判定时返回 3")
    parser.add_argument("--release-pair", action="store_true", help="逐题核对基线、候选的固定和自动四组")
    parser.add_argument("--profiles-out", type=Path, help="从完整的真实 routing 开发卷导出统计，禁止使用试跑、模拟或封存结果")
    args = parser.parse_args()
    try:
        reports = [read_report(path) for path in args.reports]
        if args.release_pair:
            release_pair([r for r, _, _ in reports])
        if args.profiles_out or any("split" in r and r["split"] != "release" for r, _, _ in reports):
            from routing_report import compare
            return compare([r for r, _, _ in reports], args)
    except (OSError, ValueError, KeyError, TypeError) as ex:
        parser.error(f"报告无效，{ex}")
    first = None
    count = 0
    lost = []
    cost_deltas = []
    cost_increased = False
    unknown_cost = False
    stops = []
    interrupted = False
    rows, notes = [], []
    for path, (r, runs, expected) in zip(args.reports, reports):
        try:
            signature = r["suiteVersion"], r["mode"], expected
            if first is None:
                first = signature
                baseline = {(c["id"], c.get("trial", 1)) for c in runs[0]["cases"] if c["passed"]}
            elif first != signature:
                parser.error("题集版本、题号、重复次数与评测模式必须相同")
            if r.get("budget") is not None:
                spent = r.get("knownSpend", "未知")
                stops.append(f"第 {len(rows)+1} 组起的批次预算 {r['currency']} {r['budget']}，已知费用合计 {spent}。")
            if r.get("stopReason"):
                interrupted = True
                reason = {"budget_limit": "剩余预算不足或已用完", "price_unknown": "无法确定单价，未继续请求",
                          "cost_unknown": "本轮费用未知", "runner_error": "沙箱异常", "interrupted": "用户停止或超时"}
                stop = r["stopReason"]
                stops.append(f"批次提前停止 · {stop} · {reason.get(stop, '未完成')}。未执行的题不参与统计。")
            for run in runs:
                count += 1
                row, details = summary(r, run, len(expected), count)
                rows.append(row)
                notes.extend(details)
                config = (r["backend"], run["model"], run["effort"], r["maxRounds"], r.get("currency", "USD"), r.get("rates"))
                unit = None if r.get("stopReason") else cost_per_success(run)
                if count == 1:
                    base_config, base_cost = config, unit
                elif config == base_config:
                    if unit is None or base_cost is None:
                        unknown_cost = True
                        cost_deltas.append(f"第 {count} 组每次成功成本无法比较。")
                    else:
                        delta = unit - base_cost
                        cost_increased |= delta > 0
                        ratio = f"（{delta / base_cost:+.2%}）" if base_cost else ""
                        cost_deltas.append(f"第 {count} 组每次成功成本相对首组变化 {config[4]} {delta:+.8f}{ratio}。")
                elif args.fail_on_cost_regression:
                    parser.error("成本回归检查需使用相同服务、模型、思考深度、轮次上限、币种和自定义单价")
                for c in run["cases"]:
                    key = c["id"], c.get("trial", 1)
                    if key in baseline and not c["passed"] and not r.get("stopReason"):
                        lost.append(f"组 {count} {key[0]} 第 {key[1]} 次")
        except (OSError, ValueError, KeyError, TypeError, AttributeError, ArithmeticError) as exc:
            parser.error(f"无法读取 {path}，请检查报告格式 ({exc})")
    if (args.fail_on_regression or args.fail_on_cost_regression) and count < 2:
        parser.error("回归检查至少需要两组模型结果")
    mode = "离线回放，模型响应、价格与用量均为模拟值。" if first[1] == "offline" else "真实调用。估算金额以服务商账单为准。"
    lines = ["# CodeTwill 模型评测", "", mode, "", *stops, "",
             "| 平台和模型 | 已测/计划 | 通过 | 平均轮次 | 平均工具调用 | 首段中位 ms | 总耗时 P95 ms | 平均费用 | 每次成功成本 |",
             "| --- | --- | --- | --- | --- | --- | --- | --- | --- |", *rows, "",
             "每次成功成本按所有已测题目的总费用除以通过次数计算，包含失败成本。不同币种分开列示。", ""]
    if lost:
        lines += ["相对首组退步的题目包括 " + "、".join(lost), ""]
    if cost_deltas:
        lines.extend(cost_deltas + [""])
    print("\n".join(lines))
    if args.markdown:
        try:
            with args.markdown.open("x", encoding="utf-8") as output:
                output.write("\n".join(lines + notes) + "\n")
            print("Markdown", args.markdown)
        except OSError as exc:
            parser.error(str(exc))
    if interrupted or (args.fail_on_cost_regression and unknown_cost):
        return 3
    return int((args.fail_on_regression and bool(lost)) or (args.fail_on_cost_regression and cost_increased))


if __name__ == "__main__":
    raise SystemExit(main())
