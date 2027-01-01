"""Execution traces with typed answers and evidence, including multi-module configuration lookups."""
import json
from routing.bank import Case, assertions, sources


def trace(lang, slot, family, name, signature, body, question, probes, table=None):
    case = Case(lang, "qa", slot, family, name)
    imports = ""
    if table:
        stem, entries = table
        if lang == "py":
            code = "rates = {\n" + "".join(f'    "{k}": {v},\n' for k, v in entries) + "}"
            imports = f"from data.{case.pkg}.{stem} import rates\n\n\n"
        elif lang == "kt":
            code = "val rates = mapOf(\n" + "".join(f'    "{k}" to {v},\n' for k, v in entries) + ")"
            imports = f"import data.{case.pkg}.rates\n\n"
        else:
            code = (f"public class {stem} {{\n    public static int rate(String key) {{\n        return switch (key) {{\n"
                    + "".join(f'            case "{k}" -> {v};\n' for k, v in entries)
                    + "            default -> 0;\n        };\n    }\n}")
            imports = f"import data.{case.pkg}.{stem};\n\n"
        case.source("data", stem, code)
    path, callee = case.method(name, signature, body, imports=imports)
    row = next(n for n, code in enumerate(sources[path].splitlines(), 1) if name + "(" in code)
    citation = f"{path}:{row}"
    calls = "、".join(f"{name}({args})" for args, _ in probes)
    answer = json.dumps([v for _, v in probes], ensure_ascii=False)
    case.finish(f"{question} 按当前实现，依次计算 {calls}。只给出一个 JSON 数组，另用反引号引用函数声明的相对路径:行号。",
                current=path, attachments=case.files[:-1], citations=[citation],
                answer=f"{answer} `{citation}`", fault=f"[] `{citation}`", tests=assertions(lang, callee, probes))


trace("py", 0, "suffix", "extension", "(path)", 'return path.rsplit("/", 1)[-1].rpartition(".")[2]',
      "这里的扩展名包含隐藏文件名吗？", [('"a.tar.gz"', "gz"), ('"/tmp/.envrc"', "envrc"), ('"lib/LICENSE"', "LICENSE")])
trace("py", 1, "closure", "captured", "(n)",
      "steps = [lambda i=i: i * n for i in range(3)]\nn += 1\nreturn sum(step() for step in steps)",
      "检查循环里的闭包何时读取变量。", [("0", 3), ("2", 9), ("-2", -3)])
trace("py", 2, "ordered", "keep_first", "(values)", 'return ",".join(dict.fromkeys(values))',
      "导出时重复标记怎么处理？", [('["z", "A", "z", "a"]', "z,A,a"), ("[]", "")])
trace("py", 4, "negative-slice", "last_items", "(text, n)", "return text[-n:]",
      "核对最近记录窗口。", [('"xyz", 0', "xyz"), ('"xyz", -1', "yz"), ('"abc", 20', "abc")])
trace("py", 5, "sentinel", "setting_value", "(row)",
      'return row.get("retries", 4) if row is not None else -1',
      "未设置、显式关掉和空对象会走同一路径吗？", [("{}", 4), ('{"retries": 0}', 0), ('{"retries": None}', None), ("None", -1)])
trace("py", 6, "quotient", "align_block", "(offset)", "return offset // 8 * 8",
      "负偏移如何对齐？", [("-1", -8), ("7", 0), ("16", 16)])

# Adapted from CodeTwill core/Context.kt (MIT). Snapshot in the fixture, never read the checkout at runtime.
trace("kt", 0, "context-units", "textUnits", "(text: String): Int",
      "= (text.sumOf { if (it.code > 127) 4L else 1L } / 3.0).let { kotlin.math.ceil(it).toInt() }",
      "核对 IDE 补全窗口的本地估算。", [('""', 0), ('"abcd"', 2), ('"a茶b"', 2), ('"🚗"', 3)])
trace("kt", 1, "null-chain", "labelOrId", "(label: String?, id: Int): String",
      '= label?.trim()?.takeUnless(String::isEmpty) ?: "item-$id"',
      "哪些标签会走编号分支？", [('null, 8', "item-8"), ('"   ", 2', "item-2"), ('" no ", 1', "no")])
trace("kt", 2, "range", "oddSeats", "(end: Int): Int", "= (1 until end step 2).sum()",
      "检查车厢座号区间的右端。", [("1", 0), ("5", 4), ("6", 9)])
trace("kt", 4, "case-int", "lowerCount", "(s: String): Int", "= s.count(Char::isLowerCase)",
      "看看非 ASCII 的字母会不会计入。", [('"Čađ2"', 2), ('"xyz!"', 3), ('"ABC"', 0)])
trace("kt", 5, "sequence-stop", "visibleSum", "(rows: List<Int>): Int",
      "= rows.asSequence().dropWhile { it < 0 }.takeWhile { it != 0 }.sum()",
      "读数序列在哪里停止累计？", [("listOf(-1, 4, -2, 0, 7)", 2), ("listOf(0, 3)", 0), ("emptyList()", 0)])
trace("kt", 6, "pairwise", "ascents", "(s: String): Int", "= s.zipWithNext().count { (a, b) -> a < b }",
      "统计字符相邻上升次数。", [('""', 0), ('"aabca"', 2), ('"bac"', 1)])

trace("java", 0, "remainder", "weekSlot", "int(int day)", "return day % 7;",
      "旧排班的负数余数是多少？", [("-8", -1), ("7", 0), ("15", 1)])
trace("java", 1, "fixed-view", "firstDelta", "int(int x)",
      "Integer[] row = {x, 2};\nvar view = java.util.Arrays.asList(row);\nview.set(0, x + 4);\nreturn row[0] - x;",
      "确认列表视图和原数组是否共享。", [("1", 4), ("-5", 4)])
trace("java", 2, "utf-length", "charUnits", "int(String s)", "return s.length();",
      "状态栏长度是按什么单位算的？", [('""', 0), ('"🌿Z"', 3), ('"雪"', 1)])
trace("java", 4, "trailing", "fieldCount", "int(String raw)", 'return raw.split(",").length;',
      "CSV 末尾空字段如何影响计数？", [('",a,,b,"', 4), ('""', 1), ('",,"', 0)])
trace("java", 5, "ordering", "queueHead", "String(String a, String b)",
      "var q = new java.util.PriorityQueue<String>(java.util.Comparator.comparingInt(String::length)\n"
      "        .thenComparing(java.util.Comparator.reverseOrder()));\nq.add(a); q.add(b);\nreturn q.remove();",
      "优先队列先取出哪个任务？", [('"az","za"', "za"), ('"zoo","ab"', "ab"), ('"t","foo"', "t")])
trace("java", 6, "postfix", "sequenceId", "int(int n)", "return n++ + ++n;",
      "核对旧编号函数的自增顺序。", [("0", 2), ("5", 12), ("-1", 0)])

# Long inputs use real lookups near both ends, with independently stated boundary probes.
def table(stem, prefix, factor):
    return stem, [(f"{prefix}-{i:04}", i * factor % 101) for i in range(420)]


trace("py", 3, "zone-fee", "zone_fee", "(zone, count)", "return rates.get(zone, 1) * count",
      "从区域表核算批次费用。", [('"Atlantic-0002", 7', 42), ('"Atlantic-0404", 8', 0), ('"missing", 2', 2)],
      table("tariffs", "Atlantic", 3))
trace("kt", 3, "sensor", "sensorAlert", "(sensor: String, reading: Int): Boolean",
      "= reading > (rates[sensor] ?: Int.MAX_VALUE)", "核对附表里的温度报警阈值。",
      [('"Coolant-0001", 4', False), ('"Coolant-0417", 53', True), ('"unlisted", 80', False)],
      table("Thresholds", "Coolant", 4))
trace("java", 3, "free-pass", "entryFee", "int(String zone, int credit)",
      "return Math.max(0, TicketPrices.rate(zone) - credit);", "看看通行抵用券能抵多少。",
      [('"Platform-0004", 1', 19), ('"Platform-0410", 3', 27), ('"Unknown", 9', 0)],
      table("TicketPrices", "Platform", 5))
trace("py", 7, "bin-capacity", "can_store", "(area, weight)",
      "return area in rates and 0 < weight <= rates[area]", "检查货位表是否允许本次入库。",
      [('"Storage-0003", 18', True), ('"Storage-0412", 49', False), ('"missing", 1', False)],
      table("capacity", "Storage", 6))
trace("kt", 7, "latency", "transferTime", "(origin: String, destination: String): Int",
      "= maxOf(rates.getValue(origin), rates.getValue(destination)) + 2", "按站点延时表核实同步耗时。",
      [('"Station-0003","Station-0414"', 72), ('"Station-0404","Station-0001"', 9)],
      table("Links", "Station", 7))
trace("java", 7, "shard", "replica", "int(String bucket, int offset)",
      "return Math.floorMod(ReplicaMap.rate(bucket) + offset, 10);", "追踪桶位表轮转后的副本编号。",
      [('"Archive-0002", -20', 6), ('"Archive-0415", 7', 5), ('"Unknown", -1', 9)],
      table("ReplicaMap", "Archive", 8))
