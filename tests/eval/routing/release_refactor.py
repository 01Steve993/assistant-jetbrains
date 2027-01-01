"""Contract migrations verified through both the provider and the adapted client."""
from routing.bank import assertions, modify
from routing.release_bank import Scenario


def migrate(lang, family, symbol, high, subject, requirement, before, after, api_checks, clients, extra=''):
    case = Scenario(lang, "refactor", family, symbol, high, subject, "API contract · " + family)
    label = "wire" if lang == "py" else "Wire"
    source = case.source("data", label, before)
    edits = [modify(source, before, after)]
    bad = list(edits)
    module = "data." + case.pkg
    if lang != "kt":
        module += "." + label
    tests = assertions(lang, module + "." + symbol, api_checks)
    if extra:
        tests += '\n' + extra.replace('@api', module + '.' + symbol)
    entry = None
    for client, signature, old, good, wrong, probes in clients:
        imp = {"py": f"from {module} import {symbol}", "kt": f"import {module}.{symbol}",
               "java": f"import static {module}.{symbol};"}[lang]
        path, call = case.method(client, signature, old, imports=imp + "\n\n")
        entry = entry or path
        edits.append(modify(path, old, good))
        bad.append(modify(path, old, wrong))
        tests += "\n" + assertions(lang, call, probes)
    case.finish(f"重构 data 中的 {symbol} 并迁移所有 app 调用方。{requirement} "
                "保留 app 的公开签名，调用方仍须使用新接口，不可复制逻辑。不要新增或移动文件。",
                current=entry, edits=edits, bad=bad, tests=tests)
    case.task["clientPaths"] = [e["path"] for e in edits[1:]]


migrate("py", "named-increment", "price_adjust", True, "订单调整项拆为具名折扣及运费",
        "把原来的有符号调整参数改为两个仅限关键字的整数 discount、postage，默认都为 0。"
        "返回先从 base 扣除折扣并以 0 托底再加运费的金额。优惠和发货入口都传入原始非负金额。",
        "def price_adjust(base, delta):\n    return base + delta",
        "def price_adjust(base, *, discount=0, postage=0):\n    return max(0, base - discount) + postage",
        [("3, discount=8, postage=5", 5), ("9", 9)],
        [("redeem", "(base, saving)", "return price_adjust(base, -saving)",
          "return price_adjust(base, discount=saving)", "return price_adjust(base, postage=saving)",
          [("8, 12", 0), ("10, 2", 8)]),
         ("freight", "(base, fee)", "return price_adjust(base, fee)", "return price_adjust(base, postage=fee)",
          "return price_adjust(base, discount=fee)", [("2, 7", 9), ("0, 1", 1)])],
        extra="try:\n    @api(3, 1)\nexcept TypeError:\n    pass\nelse:\n    raise AssertionError()")

migrate("py", "decoded-pairs", "split_caption", False, "标题从纯值迁移为二元组",
        "把参数 text 按第一个冒号拆成 (标题, 正文) 二元组。没有冒号时正文为空，保留空白。展示入口只取正文。",
        "def split_caption(text):\n    return text.split(':')[-1]",
        "def split_caption(text):\n    tag, _, body = text.partition(':')\n    return tag, body",
        [("'A:1:2'", ("A", "1:2")), ("'B'", ("B", ""))],
        [("caption_body", "(text)", "return split_caption(text)", "return split_caption(text)[1]",
          "return split_caption(text)[0]", [("'X:tail'", "tail"), ("'A:B:C'", "B:C")])])

migrate("py", "counter-input", "tag_total", False, "计数器替代重复标签序列",
        "让 tag_total 接收标签到非负出现次数的映射，返回次数总和。events_count 仍接收可迭代的标签，先聚合再调用。",
        "def tag_total(tags):\n    return len(tags)",
        "def tag_total(tags):\n    return sum(tags.values())",
        [("{'a': 2, 'b': 4}", 6), ("{}", 0)],
        [("events_count", "(tags)", "return tag_total(tags)",
          "from collections import Counter\n    return tag_total(Counter(tags))",
          "return tag_total(dict.fromkeys(tags, 1))", [("['a','a','b']", 3), ("iter(['x','y'])", 2)])])

migrate("py", "tenant-view", "choose_role", True, "默认角色由透传改为显式缺失",
        "函数接收的映射不变，键不存在时改为返回 None。app 的 display_role 遇到 None 显示 guest，"
        "can_publish 在返回值为 editor 或 owner 时才通过，空串是显式的非授权值。",
        "def choose_role(record):\n    return record.get('role', 'editor')",
        "def choose_role(record):\n    return record.get('role')",
        [("{}", None), ("{'role':''}", "")],
        [("display_role", "(record)", "return choose_role(record)",
          "role = choose_role(record)\n    return 'guest' if role is None else role", "return choose_role(record) or 'guest'",
          [("{}", "guest"), ("{'role':''}", "")]),
         ("can_publish", "(record)", "return bool(choose_role(record))",
          "return choose_role(record) in ('owner', 'editor')", "return choose_role(record) is not None",
          [("{}", False), ("{'role':'owner'}", True), ("{'role':'reader'}", False)])])

migrate("kt", "event-pair", "firstSignal", False, "最早事件改为携带原始下标",
        "在 List<Int> 中找第一个正值，返回 Pair<Int, Int>?，先零基位置再数值，没有则 null。"
        "banner 保持返回该正值，缺失时返回 -1。",
        "fun firstSignal(data: List<Int>): Int = data.firstOrNull { it > 0 } ?: -1",
        "fun firstSignal(data: List<Int>): Pair<Int, Int>? = data.withIndex().firstOrNull { it.value > 0 }?.let { it.index to it.value }",
        [("emptyList()", None)],
        [("banner", "(values: List<Int>): Int", "= firstSignal(values)", "= firstSignal(values)?.second ?: -1",
          "= firstSignal(values)?.first ?: -1", [("listOf(0,9)", 9), ("emptyList()", -1)])],
        "eq(@api(listOf(-2,8,6)), 1 to 8)")

migrate("kt", "resize-threshold", "packPages", False, "分片大小由硬编码改为显式参数",
        "新增必填参数 width: Int，按该大小分组字符串，末组保留。width 小于 1 返回空列表。"
        "compact 调用宽度为 3，wide 调用宽度为 5，两者均用 / 连接。",
        "fun packPages(text: String): List<String> = text.chunked(2)",
        "fun packPages(text: String, width: Int): List<String> = if (width < 1) emptyList() else text.chunked(width)",
        [('"abcd", 2', ["ab", "cd"]), ('"abc", 0', [])],
        [("compact", "(s: String): String", '= packPages(s).joinToString("/")', '= packPages(s, 3).joinToString("/")',
          '= packPages(s, 2).joinToString("/")', [('"abcdefgh"', "abc/def/gh")]),
         ("wide", "(s: String): String", '= packPages(s).joinToString("/")', '= packPages(s, 5).joinToString("/")',
          '= packPages(s, 3).joinToString("/")', [('"abcdef"', "abcde/f")])])

migrate("kt", "risk-sum", "billUnits", True, "合计结果扩宽并将截断留给展示层",
        "接口仍接收 List<Int> 的非负计量，结果改为 Long，精确求和。展示入口输出完整十进制字符串。"
        "配额入口仍返回 Int，超过上限应饱和。",
        "fun billUnits(row: List<Int>): Int = row.sum()",
        "fun billUnits(row: List<Int>): Long = row.sumOf { it.toLong() }",
        [("listOf(2000000000,2000000000)", 4000000000)],
        [("asLabel", "(row: List<Int>): String", '= "units:" + billUnits(row)', "= billUnits(row).toString()",
          "= billUnits(row).toInt().toString()", [("listOf(2000000000,2000000000)", "4000000000")]),
         ("quotaCap", "(row: List<Int>): Int", "= billUnits(row)",
          "= billUnits(row).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()", "= billUnits(row).toInt()",
          [("listOf(Int.MAX_VALUE, 12)", 2147483647), ("listOf(7, 6)", 13)])])

migrate("kt", "signed-action", "gateMode", True, "布尔状态演进为显式拒绝和待审",
        "在原文件定义 enum class Access { OPEN, REVIEW, DENIED }，接口返回 Access。"
        "负分拒绝，0 到 9 待审，至少 10 开放。allowSync 只在 OPEN 时允许，needsReview 仅 REVIEW 时为真。",
        "fun gateMode(score: Int): Boolean = score >= 0",
        "enum class Access { OPEN, REVIEW, DENIED }\nfun gateMode(score: Int): Access = when { score < 0 -> Access.DENIED; score < 10 -> Access.REVIEW; else -> Access.OPEN }",
        [],
        [("allowSync", "(n: Int): Boolean", "= gateMode(n)", "= gateMode(n) == data.field.signedaction.Access.OPEN",
          "= gateMode(n) != data.field.signedaction.Access.DENIED", [("1", False), ("10", True), ("-1", False)]),
         ("needsReview", "(n: Int): Boolean", "= !gateMode(n)", "= gateMode(n) == data.field.signedaction.Access.REVIEW",
          "= gateMode(n) != data.field.signedaction.Access.OPEN", [("-2", False), ("9", True), ("10", False)])],
        "eq(@api(10), data.field.signedaction.Access.OPEN)")


def wire(method):
    return "public final class Wire {\n    public static " + method + "\n}"


migrate("java", "ext-opt", "extensionOf", False, "无扩展名用可选值表达",
        "改为返回 java.util.Optional<String>。取最后一个点后面的内容，保留大小写。"
        "没有点、最后一个点在首位或末位时返回空 Optional。展示端统一用 none 代替空值。",
        wire("String extensionOf(String s) { return s.substring(s.lastIndexOf('.') + 1); }"),
        wire("""java.util.Optional<String> extensionOf(String s) {
        int i = s.lastIndexOf('.');
        return i < 1 || i == s.length() - 1 ? java.util.Optional.empty() : java.util.Optional.of(s.substring(i+1));
    }"""),
        [],
        [("badgeText", "String(String name)", "return extensionOf(name);",
          'return extensionOf(name).orElse("none");', 'return extensionOf(name).orElse("");',
          [('"run.tar.Xz"', "Xz"), ('"a."', "none"), ('".config"', "none"), ('"docs"', "none")])],
        'eq(@api("p.q"), java.util.Optional.of("q"));')

migrate("java", "direction-flag", "sortColumns", False, "排序方向拆分为调用端选择",
        "加必填 boolean descending 参数，返回一份新列表，true 降序否则升序，不修改原列表。"
        "leftColumn 返回排好序的最小元素，rightColumn 返回倒序的首个元素，列表均非空。",
        wire("java.util.List<Integer> sortColumns(java.util.List<Integer> items) { return items; }"),
        wire("""java.util.List<Integer> sortColumns(java.util.List<Integer> items, boolean descending) {
        var out = new java.util.ArrayList<>(items);
        out.sort(descending ? java.util.Comparator.reverseOrder() : java.util.Comparator.naturalOrder());
        return out;
    }"""),
        [],
        [("leftColumn", "int(java.util.List<Integer> row)", "return sortColumns(row).get(0);",
          "return sortColumns(row, false).get(0);", "return sortColumns(row, true).get(0);",
          [("java.util.List.of(3,1,4)", 1), ("java.util.List.of(7)", 7)]),
         ("rightColumn", "int(java.util.List<Integer> row)", "return sortColumns(row).get(0);",
          "return sortColumns(row, true).get(0);", "return sortColumns(row, false).get(0);",
          [("java.util.List.of(7,9,1)", 9)])],
        "eq(@api(java.util.List.of(2,1), false), java.util.List.of(1,2));")

migrate("java", "value-bounds", "allowedRange", True, "校验区间改为闭区间记录并保留禁用状态",
        "在 Wire 内定义 public record Bounds(int low, int high) {}。"
        "allowedRange 的前两个参数改为一个 Bounds，之后仍接 int value，校验上下界均包含，反向区间禁用。"
        "primary 的范围为 1 至 10，guest 的范围为 0 至 0。",
        wire("boolean allowedRange(int low, int high, int value) { return low <= value && value < high; }"),
        wire("boolean allowedRange(Bounds range, int value) { return range.low() <= value && value <= range.high(); }\n"
             "    public record Bounds(int low, int high) {}"),
        [],
        [("primary", "boolean(int n)", "return allowedRange(1, 10, n);",
          "return allowedRange(new data.field.valuebounds.Wire.Bounds(1,10), n);",
          "return allowedRange(new data.field.valuebounds.Wire.Bounds(0,9), n);",
          [("0", False), ("10", True), ("11", False)]),
         ("guest", "boolean(int n)", "return allowedRange(0, 0, n);",
          "return allowedRange(new data.field.valuebounds.Wire.Bounds(0,0), n);",
          "return allowedRange(new data.field.valuebounds.Wire.Bounds(0,1), n);", [("0", True), ("1", False)])],
        "eq(@api(new data.field.valuebounds.Wire.Bounds(9,1), 4), false);")

migrate("java", "overdraw-hook", "takeStock", True, "透支策略作为回调从调用端传入",
        "新增最后一个参数 java.util.function.IntUnaryOperator shortage。库存足够时返回余额，不能调用回调。"
        "不够时把正的缺口传给回调并返回它的结果。两个数都非负。"
        "reservePartial 发生缺口时返回 0，reserveStrict 返回缺口的相反数。",
        wire("int takeStock(int have, int need) { return have - need; }"),
        wire("""int takeStock(int have, int need, java.util.function.IntUnaryOperator shortage) {
        return have >= need ? have - need : shortage.applyAsInt(need - have);
    }"""),
        [("1, 5, n -> n * 3", 12), ("8, 2, n -> 0", 6)],
        [("reservePartial", "int(int h, int n)", "return takeStock(h, n);",
          "return takeStock(h, n, gap -> 0);", "return takeStock(h, n, gap -> gap);",
          [("4,7", 0), ("9,5", 4)]),
         ("reserveStrict", "int(int h, int n)", "return takeStock(h, n);",
          "return takeStock(h, n, gap -> -gap);", "return takeStock(h, n, gap -> 0);",
          [("4,7", -3), ("5,1", 4)])],
        "int[] count = {0};\neq(@api(8, 8, n -> ++count[0]), 0);\neq(count[0], 0);")
