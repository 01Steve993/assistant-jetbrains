"""Code reading tasks with executable answers, without relying on model grading."""
import json
from routing.bank import assertions, sources
from routing.release_bank import Scenario


def analyze(lang, family, symbol, signature, body, probes, high, cause, origin):
    scenario = Scenario(lang, "qa", family, symbol, high, cause, origin)
    path, func = scenario.method(symbol, signature, body)
    row = next(n for n, code in enumerate(sources[path].splitlines(), 1) if symbol + "(" in code)
    mark = f"{path}:{row}"
    query = "、".join(f"{symbol}({args})" for args, _ in probes)
    answers = json.dumps([v for _, v in probes], ensure_ascii=False)
    scenario.finish(f"核对 {symbol} 现有行为。分别单独调用 {query} 的结果是什么？请按顺序输出 JSON 数组，"
                    "再用反引号标注函数声明所在的相对路径:行号。不要附加解释。",
                    current=path, citations=[mark], answer=f"{answers} `{mark}`",
                    fault=f"[] `{mark}`", tests=assertions(lang, func, probes))


analyze("py", "folded-keys", "folded_slots", "(words)",
        "from collections import Counter\n"
        "slots = Counter(k.casefold() for k in words)\n"
        "slots.subtract(['strasse', 'i'])\n"
        "return list((+slots).elements())",
        [("['Straße','A','STRASSE','a']", ["strasse", "a", "a"]), ("['I','I','b']", ["i", "b"]), ("[]", [])],
        False, "多重集合一元正号删除非正值并保持首次出现次序", "collections.Counter")

analyze("py", "queue-capacity", "banner_tail", "(tokens, n)",
        "from collections import deque\n"
        "buf = deque(['#'], maxlen=n)\nbuf.extendleft(tokens)\nbuf.rotate()\nreturn ''.join(buf)",
        [("'ABC', 3", "ACB"), ("'XY', 4", "#YX"), ("'X', 0", "")],
        False, "定长双端队列头插入后旋转", "collections.deque")

analyze("py", "cursor-groups", "settle_feed", "(feed)",
        "from itertools import groupby\n"
        "batches = groupby(feed)\n"
        "first = next(batches, None)\nsecond = next(batches, None)\n"
        "return [len(list(t[1])) for t in (first, second) if t is not None]",
        [("'AABCC'", [0, 1]), ("'XXX'", [0]), ("''", [])],
        True, "分组消费共享游标使结算批次提前耗尽", "itertools.groupby")

analyze("py", "nested-views", "post_balance", "(deltas)",
        "from collections import ChainMap\n"
        "book = ChainMap({'balance': 12})\nbranch = book.new_child()\n"
        "for delta in deltas:\n    branch['balance'] += delta\n"
        "return [book['balance'], branch['balance'], len(branch.maps[0])]",
        [("[1, -3]", [12, 10, 1]), ("[]", [12, 12, 0]), ("[0]", [12, 12, 1])],
        True, "分层账本映射读穿透与局部写入", "collections.ChainMap")

analyze("kt", "overlap-tail", "frameLabels", "(s: String): String",
        '= s.windowed(3, step = 2, partialWindows = true).joinToString("/") { it.reversed() }',
        [('"abcde"', "cba/edc/e"), ('"xy"', "yx"), ('""', "")],
        False, "有交叠的末尾短窗口仍被输出", "kotlin.text.windowed")

analyze("kt", "builder-alias", "tileString", "(s: String): String",
        """{
    val builder = StringBuilder(s)
    val alias = builder.also { it.append('!') }
    val copy = alias.toString()
    builder.reverse()
    return copy + "/" + alias
}""",
        [('"ab"', "ab!/!ba"), ('"1"', "1!/!1"), ('""', "!/!")],
        False, "可变构造器别名原地反转与字符串快照不同步", "kotlin.also")

analyze("kt", "strict-pass", "acceptAudit", "(values: List<Int>): Int",
        """{
    var count = 0
    val blocked = values.asSequence().onEach { count++ }.takeWhile { it >= 0 }.any { it == 8 }
    return if (blocked) -count else count
}""",
        [("listOf(1,-3,8)", 2), ("listOf(0,8,1)", -2), ("emptyList()", 0)],
        True, "审计序列提前短路仍消费第一条界外记录", "kotlin.sequences.takeWhile")

analyze("kt", "merge-collision", "accountMerge", "(keys: List<String>): String",
        """{
    val lookup = keys.withIndex().associate { it.value.trim() to it.index }
    return lookup.entries.joinToString { it.key + it.value }
}""",
        [('listOf(" b", "a", "b ")', "b2, a1"), ('listOf("", " ", "Q")', "1, Q2"), ("emptyList()", "")],
        True, "身份规范化后键冲突覆盖值但未改变顺序", "kotlin.collections.associate")

analyze("java", "boxed-remove", "dropAt", "String(int n)",
        """var items = new java.util.ArrayList<>(java.util.List.of(1, 0, 1, 2));
items.remove(Integer.valueOf(n));
items.remove(0);
return items.toString();""",
        [("1", "[1, 2]"), ("0", "[1, 2]"), ("3", "[0, 1, 2]")],
        False, "装箱重载按值删除再按索引删除", "java.util.ArrayList.remove")

analyze("java", "duration-parts", "delayLabel", "String(int ms)",
        """var delay = java.time.Duration.ofMillis(ms);
return delay.getSeconds() + "/" + delay.toMillisPart();""",
        [("-1", "-1/999"), ("1005", "1/5"), ("-2000", "-2/0")],
        False, "负毫秒时间被规范到前一整秒", "java.time.Duration")

analyze("java", "alias-write", "redactRange", "String(int end)",
        """var audit = new java.util.ArrayList<>(java.util.List.of("A", "B", "C", "D"));
var window = audit.subList(1, end);
java.util.Collections.reverse(window);
window.removeIf("B"::equals);
return String.join("", audit);""",
        [("1", "ABCD"), ("3", "ACD"), ("4", "ADC")],
        True, "修改脱敏清单视图同步改变原始记录", "java.util.List.subList")

analyze("java", "quota-merge", "rebalance", "int(int delta)",
        """var limits = new java.util.HashMap<String,Integer>();
limits.put("live", 6);
limits.merge("live", delta, (left, right) -> left + right == 0 ? null : left + right);
return limits.computeIfAbsent("live", key -> 12);""",
        [("-6", 12), ("-7", -1), ("0", 6)],
        True, "配额合并返回空值导致重新创建条目", "java.util.Map.merge")
