"""Enforce only the advertised neighboring convention, in addition to functional behavior."""
from routing.release_bank import change


def follow(lang, family, name, signature, requirement, neighbor, sample, solution, wrong, tests, high, style, rules):
    stub = {"py": "raise NotImplementedError", "kt": "= TODO()", "java": "throw new UnsupportedOperationException();"}
    change(lang, family, name, signature, stub[lang], solution, wrong, requirement, tests, high, style,
           "package convention · " + neighbor, peer=(neighbor, signature, sample),
           rules=tuple((rule, rf"\b{rule}\b") for rule in rules.split()))


follow("py", "equal-keys", "count_key", "(keys, needle)",
       "非降序整数列表里查目标出现的次数。按相邻写法用标准库两次二分计算边界，不要遍历。",
       "key_span", "from bisect import bisect_left, bisect_right\n"
       "lo = bisect_left(keys, needle)\nhi = bisect_right(keys, needle)\nreturn lo, hi",
       "from bisect import bisect_left, bisect_right\nlo = bisect_left(keys, needle)\n"
       "hi = bisect_right(keys, needle)\nreturn hi - lo",
       "return int(needle in keys)",
       [("[1,2,2,2,3], 2", 3), ("[], 1", 0), ("[1,3], 2", 0), ("[4], 4", 1)],
       False, "有序重复项计数使用同包标准库二分边界", "call_bisect_left call_bisect_right")

follow("py", "cheap-slots", "cheapest_slots", "(entries, n)",
       "entries 为 (名称, 成本) 元组的可迭代对象。返回成本最低的前 n 个元组组成的列表，按成本升序，同成本保留输入顺序。使用同包的标准库堆函数和 key 参数。n 非负。",
       "premium_slots", "import heapq\nreturn heapq.nlargest(n, entries, key=lambda item: item[1])",
       "import heapq\nreturn heapq.nsmallest(n, entries, key=lambda item: item[1])",
       "return sorted(entries)[:n]",
       [("[('b',4), ('c',1), ('a',1)], 2", [('c',1),('a',1)]), ("[], 3", []),
        ("iter([('a', 2)]), 0", []), ("[('a', 3)], 2", [('a', 3)])],
       False, "最便宜的记录按成本稳定取前几项", "call_nsmallest keyword")

follow("py", "money-round", "refund_parts", "(value)",
       "金额是精确的十进制字符串，换算成整数分，半分舍向远离零的方向。使用同包的十进制量化方式，禁止转 float。",
       "hold_parts", "from decimal import Decimal, ROUND_DOWN\nparts = Decimal(value) * 100\n"
       "return int(parts.quantize(Decimal('1'), rounding=ROUND_DOWN))",
       "from decimal import Decimal, ROUND_HALF_UP\nparts = Decimal(value) * 100\n"
       "return int(parts.quantize(Decimal('1'), rounding=ROUND_HALF_UP))",
       "return int(float(value) * 100)",
       [("'1.005'", 101), ("'-3.125'", -313), ("'17'", 1700), ("'0.0001'", 0)],
       True, "退款要求保留十进制量化与明确半分舍入", "call_Decimal call_quantize ROUND_HALF_UP")

follow("py", "guard-index", "first_denied", "(ids, allowed)",
       "返回第一个不在允许集合中的 ID 的一基位置。找不到返回 0。沿用生成器表达式和带默认值的短路取值写法。",
       "first_granted", "return next((i for i, uid in enumerate(ids, 1) if uid in allowed), 0)",
       "return next((i for i, uid in enumerate(ids, 1) if uid not in allowed), 0)",
       "return sum(uid not in allowed for uid in ids)",
       [("[1,2,3], {1,2}", 3), ("[], set()", 0), ("[9,2], {1}", 1), ("[1], {1}", 0)],
       True, "首个未经授权位置采用短路生成器索引", "call_next GeneratorExp call_enumerate")

follow("kt", "grouped-letters", "leadingCounts", "(labels: List<String>): Int",
       "忽略空串，按首字符分组。返回最大组的项目数，无有效标签返回 0。沿用相邻函数中的分组计数管道。",
       "trailingCounts", """= labels.filter { it.isNotEmpty() }
    .groupingBy { it.last() }.eachCount().values.maxOrNull() ?: 0""",
       """= labels.filter { it.isNotEmpty() }
    .groupingBy { it.first() }.eachCount().values.maxOrNull() ?: 0""",
       "= labels.distinct().size",
       [('listOf("aa","ab","","cd")', 2), ('listOf("","")', 0), ("emptyList()", 0),
        ('listOf("a","a","a")', 3)],
       False, "同包标签统计使用惰性分组与计数", "groupingBy eachCount")

follow("kt", "error-spans", "missingRanges", "(codes: String): String",
       "在文本中提取所有严格形如 E- 后接三个 ASCII 数字的片段，按顺序以分号拼接，使用同包正则查找和聚合惯例。第四位允许仍是数字。",
       "notices", '= Regex("N-[0-9]{2}").findAll(codes).joinToString(";") { it.value }',
       '= Regex("E-[0-9]{3}").findAll(codes).joinToString(";") { it.value }',
       '= Regex("E-[0-9]+").findAll(codes).joinToString(";") { it.value }',
       [('"E-1200 E-20"', "E-120"), ('"E-100E-200"', "E-100;E-200"), ('"N-00"', "")],
       False, "错误码集合沿用正则匹配序列连接", "findAll joinToString Regex")

follow("kt", "bucket-load", "chargePeaks", "(deltas: List<Int>): Int",
       "初始余额为 0，求逐笔入账后的最大余额（含初始值），所有加法都在 Int 范围。使用同包累积折叠后求极值的方式。",
       "chargeTroughs", "= deltas.runningFold(0) { sum, d -> sum + d }.minOrNull() ?: 0",
       "= deltas.runningFold(0) { sum, d -> sum + d }.maxOrNull() ?: 0",
       "= deltas.maxOrNull() ?: 0",
       [("listOf(2,5,-8)", 7), ("emptyList()", 0), ("listOf(-5,-6)", 0), ("listOf(-3,5,1)", 3)],
       True, "峰值余额必须包含入账前的零基线", "runningFold")

follow("kt", "base-grants", "activeGrants", "(entries: List<String>): List<String>",
       "只接受以 + 开头且后面非空的授权记录，去一个 +，去重并保序。按照同包写法用列表构建器和集合跟踪，禁止修改入参。",
       "revokedGrants", """= buildList {
    val seen = mutableSetOf<String>()
    for (entry in entries) {
        if (!entry.startsWith("-") || entry.length < 2) continue
        val key = entry.drop(1)
        if (seen.add(key)) add(key)
    }
}""",
       """= buildList {
    val seen = mutableSetOf<String>()
    for (entry in entries) {
        if (!entry.startsWith("+") || entry.length < 2) continue
        val key = entry.drop(1)
        if (seen.add(key)) add(key)
    }
}""",
       '= entries.filter { it.startsWith("+") }.map { it.drop(1) }',
       [('listOf("+a","-x","+a","+b")', ["a", "b"]), ('listOf("+","++c")', ["+c"]), ('listOf("-x")', [])],
       True, "授权键的插入去重使用同包的列表构建器", "buildList seen add")

follow("java", "partial-future", "lastLetter", "String(String value)",
       "非空的 ASCII 字符串返回最后一个字符，null 或空串返回 ?，使用同包的可选值链。",
       "firstLetter", """return java.util.Optional.ofNullable(value)
    .filter(s -> !s.isEmpty()).map(s -> s.substring(0, 1)).orElse("?");""",
       """return java.util.Optional.ofNullable(value)
    .filter(s -> !s.isEmpty()).map(s -> s.substring(s.length() - 1)).orElse("?");""",
       'return value == null || value.isEmpty() ? "?" : value.substring(0,1);',
       [('"read"', "d"), ("null", "?"), ('""', "?"), ('"x"', "x")],
       False, "尾字母回退使用可选链的缺省值", "ofNullable map orElse")

follow("java", "nested-join", "pathGroup", "String(String[] items)",
       "通过同包字符串连接器把所有段用 / 连接并包在一对尖括号内，空数组也有外层括号。",
       "queryGroup", """var joiner = new java.util.StringJoiner("&", "?", "#");
for (String item : items) joiner.add(item);
return joiner.toString();""",
       """var joiner = new java.util.StringJoiner("/", "<", ">");
for (String item : items) joiner.add(item);
return joiner.toString();""",
       'return String.join("/", items);',
       [('new String[]{"a","b"}', "<a/b>"), ("new String[0]", "<>"), ('new String[]{"","z"}', "</z>")],
       False, "路径成组输出沿用内置连接器的首尾包围符", "StringJoiner add")

follow("java", "stock-snapshot", "remainingSeats", "int(java.util.BitSet used, int size)",
       "返回非负编号区间 [0,size) 内未占用的座位数。size 非负，位图中可能有区间外的脏数据。使用同包 BitSet 的范围副本和位数统计，不修改输入。",
       "occupiedSeats", """java.util.BitSet window = used.get(0, size);
return window.cardinality();""",
       """java.util.BitSet window = used.get(0, size);
return size - window.cardinality();""",
       "return size - used.cardinality();",
       [("java.util.BitSet.valueOf(new long[]{13L}), 3", 1), ("new java.util.BitSet(), 2", 2),
        ("java.util.BitSet.valueOf(new long[]{1L}), 0", 0)],
       True, "可售库存要求只统计指定窗口内的位图快照", "get cardinality")

follow("java", "masked-bits", "canRestore", "boolean(int grants, int required)",
       "所有请求位均被授予且 required 非零时才通过。使用同包的位与和中间变量命名。",
       "canPreview", "int matched = grants & required;\nreturn matched != 0;",
       "int matched = grants & required;\nreturn required != 0 && matched == required;",
       "return (grants & required) == required;",
       [("7,3", True), ("5,3", False), ("1,0", False), ("-1,8", True)],
       True, "恢复权限的全位校验需保留同包中间变量", "matched")
