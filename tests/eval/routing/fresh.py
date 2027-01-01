"""Fourth set of independent repositories for paired, whole-plugin trials."""
from routing.bank import Case, assertions, modify, oracles, repair, sources
from routing.questions import trace
from routing.recovery import clarify, followup
from routing.retrieval import locate
from routing.styles import style


trace("py", 12, "strap", "pack_runs", "(s)", 'return "-".join(s.split()).count("-")',
      "连续空白会添加几个连接符？", [('" t  v "', 1), ('"a-b c"', 2), ('"   "', 0)])
trace("py", 13, "shelf", "mark_shelf", "(n)", "slots = [[]] * 3\nslots[n % 3].append(n)\nreturn sum(map(len, slots))",
      "几个位置的底层列表是否共享引用？", [("5", 3), ("-1", 3)])
trace("py", 14, "serial", "classify_pin", "(s)", 'return s.isdecimal() and len(s) == 2',
      "这段判定限定了 ASCII 吗？", [('"²3"', False), ('"２3"', True), ('"+1"', False)])
trace("py", 15, "closures", "fees", "(x)", "rows = [lambda z: z + i for i in (1, 4, 7)]\nreturn rows[0](x) - rows[2](0)",
      "注意闭包读取 i 的时机。", [("9", 9), ("-2", -2), ("0", 0)])
trace("kt", 12, "slice-step", "sumMarks", "(n: Int): Int", "= (n downTo 1 step 3).sum()",
      "倒计时采样怎样计分？", [("7", 12), ("5", 7), ("0", 0)])
trace("kt", 13, "optional", "keepTag", "(s: String?): String", '= s?.substringAfter("#")?.take(2) ?: "NA"',
      "哪些值会走备用分支？", [('null', 'NA'), ('"nocode"', 'no'), ('"#"', '')])
trace("kt", 14, "twice", "emitTwice", "(n: Int): String", '= "$n:${n + 2}" + n',
      "给出插值和拼接的实际输出。", [("3", "3:53"), ("-1", "-1:1-1")])
trace("kt", 15, "carry", "rankAt", "(x: Int): Int", "= when (x) { in 2..5 -> x * 2; in 5..9 -> 10 - x; else -> -1 }",
      "检查重叠的分支匹配顺序。", [("5", 10), ("9", 1), ("1", -1)])
trace("java", 12, "ascii-digit", "digitCode", "int(char x)", "return x - 'A' + 1;",
      "字符编码怎样参与算术运算？", [("'A'", 1), ("'a'", 33), ("'@'", 0)])
trace("java", 13, "stamp", "keepStamp", "int(int x)", "try { return x++; } finally { x *= 2; }",
      "检查 finally 分支对返回值的影响。", [("2", 2), ("-4", -4)])
trace("java", 14, "div-sign", "slotOffset", "int(int x)", "return x % 4 - Math.floorMod(x, 4);",
      "核对负号对余数的影响。", [("-5", -4), ("-4", 0), ("3", 0)])
trace("java", 15, "punctuation", "normalized", "String(String s)", 'return s.replaceFirst("[ae]", "_").replace("aa", "!");',
      "替换逻辑的顺序如何影响结果？", [('"aaae"', "_!e"), ('"eaa"', "_!"), ('"AA"', "AA")])

locate("py", 12, "poll-list", "poll_next", "检查循环和退出前的上报。",
       "|def poll_next(p):\n    return p + 1",
       "from data.@pkg.Policy import poll_next\ndef poll(p):\n    while p < 5:\n        |p = poll_next(p)\n    |return poll_next(p)")
locate("py", 13, "frame-width", "frame_size", "有函数内的局部导入和别名。",
       "|def frame_size(x):\n    return x + 2",
       "def badge(n):\n    from data.@pkg.Policy import frame_size as border\n    |return border(n) * 2",
       "from data.@pkg import Policy\n|widths = {i: Policy.frame_size(i) for i in range(4)}", aliases=["border"])
locate("py", 14, "sticker", "sticker_id", "排除模块里的运行示例。", "|def sticker_id(i):\n    return str(i)",
       'from data.@pkg.Policy import sticker_id\nsnippet = "sticker_id(5)"\n|featured = sticker_id(4)')
locate("py", 15, "ticker", "cadence", "在对象初始化和装饰器中确认真实使用。",
       "|def cadence(n):\n    return n * 2",
       "from data.@pkg.Policy import cadence\nclass Clock:\n    |step = cadence(12)\n    def tick(self):\n        |return cadence(self.step)",
       "from data.@pkg.Policy import cadence\ndef every(step):\n    return lambda f: f\n|@every(cadence(3))\ndef zero():\n    return 0")
locate("kt", 12, "badge-label", "badgeIndex", "检查普通字符串中的运算。",
       "|fun badgeIndex(i: Int) = i - 1", 'import data.@pkg.badgeIndex\n|fun legend(i: Int) = "row: ${badgeIndex(i) + 1}"\nval help = "badgeIndex(0)"')
locate("kt", 13, "card-line", "cardWidth", "处理方法引用、别名和嵌套模板。",
       "|fun cardWidth(n: Int) = n + 2",
       'import data.@pkg.cardWidth as calcCard\n|fun preview(n: Int) = "card ${listOf(n).map { "${calcCard(it)}" }}"',
       "import data.@pkg.cardWidth\nval measure = ::cardWidth\n|fun draw(n: Int = cardWidth(0)) = n", aliases=["calcCard"])
locate("kt", 14, "scene", "sceneNo", "核对原始多行文本。",
       "|fun sceneNo(k: Int) = k + 1",
       'import data.@pkg.sceneNo\nval demo = """\nsceneNo(8)\n|next=${sceneNo(7)}\n"""')
locate("kt", 15, "percent", "asPercent", "检查转义符和多个插值。",
       "|fun asPercent(n: Int) = n * 100",
       'import data.@pkg.asPercent\nval demo = "\\${asPercent(0)}"\n|fun label(n: Int) = "${asPercent(n)} / ${asPercent(1)}"',
       'import data.@pkg.asPercent\nval block = """\n|${asPercent(4)}\n"""')
locate("java", 12, "hatch", "hatchCode", "查出多个字段的默认初始化。",
       "|public static int hatchCode(int x) { return x ^ 7; }",
       "import data.@pkg.Policy;\n|static final int HATCH = Policy.hatchCode(3);\n|int other = Policy.hatchCode(HATCH);")
locate("java", 13, "segment", "segmentKey", "包含方法引用和全限定名。",
       "|public static int segmentKey(int n) { return n / 3; }",
       "import data.@pkg.Policy;\njava.util.function.IntUnaryOperator hook = Policy::segmentKey;\n|int get() { return Policy.segmentKey(7); }",
       "|int group(int n) { return data.@pkg.Policy.segmentKey(n); }")
locate("java", 14, "marker", "markOk", "核验断言。",
       "|public static boolean markOk(int x) { return x == 4; }",
       'import static data.@pkg.Policy.markOk;\n|void verify() { assert markOk(4); }\nString text = "markOk(3)";')
locate("java", 15, "pulse", "pulseCount", "有流式调用和局部匿名函数。",
       "|public static int pulseCount(int v) { return v * 2; }",
       "import data.@pkg.Policy;\nint[] count(int[] arr) {\n    |return java.util.Arrays.stream(arr).map(v -> Policy.pulseCount(v)).toArray();\n}",
       "import static data.@pkg.Policy.pulseCount;\n|int once() { return pulseCount(2); }")

repair("py", 12, "refund-lines", "allow_refund", "(paid, lines)", "return sum(lines) <= paid",
       "return all(n > 0 for n in lines) and sum(lines) <= paid", "return all(n > 0 for n in lines)",
       "非负整数支付额 paid，所有退款明细必须为正整数，合计不能超过实付，空列表合规。",
       [("10,[3,7]", True), ("10,[0,2]", False), ("1,[2]", False), ("0,[]", True), ("4,[-3,5]", False)])
repair("py", 13, "gate-index", "seat_row", "(label)", 'return label[0]',
       'return label.rstrip("0123456789")', 'return label[:-1]',
       "去掉末尾整段 ASCII 座号数字，保留前面的行标，包括中间数字。无后缀则不变。",
       [('"AA34"', "AA"), ('"B2X"', "B2X"), ('"4"', ""), ('""', "")])
repair("py", 14, "deduct", "without_lowest", "(xs)", "return sum(xs) - min(xs)",
       "return sum(xs) - min(xs, default=0)", "return sum(x for x in xs if x != min(xs))",
       "求整数成绩总分，去掉一个最低成绩，若最低分有多个只能去掉一次，空列表为 0。",
       [("[3,3,8]", 11), ("[]", 0), ("[-9,-8]", -8)])
repair("py", 15, "queue-priority", "next_queue", "(jobs)", 'return max(jobs)[1]',
       'return min(jobs, key=lambda job: (-job[0], job[1]))[1] if jobs else ""', 'return max(jobs)[1] if jobs else ""',
       "jobs 为 (优先级, 队列名) 列表。选最高优先级，并列时队列名字典序最小者胜出，返回队列名，空列表返回空串。",
       [('[(2,"z"),(2,"a"),(1,"A")]', "a"), ("[]", ""), ('[(-1,"u"),(1,"z")]', "z")])

repair("kt", 12, "lease-period", "leaseAllows", "(now: Int, issued: Int, ttl: Int, revoked: Boolean): Boolean",
       "= now < issued + ttl", "= !revoked && now >= issued && now.toLong() - issued < ttl",
       "= !revoked && now >= issued && now < issued + ttl",
       "授权自 issued 时刻起生效，只持续 ttl 秒，到期立即失效。撤销或非正时长一律拒绝。秒数为 Int，避免时间相加溢出。",
       [("5,5,3,false", True), ("8,5,3,false", False), ("7,5,3,true", False), ("1,4,2,false", False),
        ("1,1,0,false", False), ("Int.MAX_VALUE,Int.MAX_VALUE-2,5,false", True)])
repair("kt", 13, "paren", "unwrapOnce", "(s: String): String", '= s.trim(\'(\', \')\')',
       '= s.removeSurrounding("(", ")")', '= s.removePrefix("(").removeSuffix(")")',
       "仅当文本有成对的首尾圆括号时去掉最外一对。",
       [('"(a"', '(a'), ('"((x))"', '(x)'), ('"()"', ''), ('"a)"', 'a)')])
repair("kt", 14, "chunk-last", "lastBlock", "(n: Int, block: Int): Int", "= n % block",
       "= if (n <= 0 || block <= 0) 0 else (n - 1) % block + 1", "= if (block <= 0) 0 else n % block",
       "一共 n 条，每批 block 条，返回最后一批的实际数量。任一参数非正时返回 0。",
       [("10,5", 5), ("0,3", 0), ("4,0", 0), ("6,5", 1)])
repair("kt", 15, "inbox", "recentKinds", "(kinds: List<String>, n: Int): List<String>", "= kinds.take(n)",
       "= kinds.asReversed().filter { it.isNotBlank() }.distinct().take(n.coerceAtLeast(0))",
       "= kinds.asReversed().take(n.coerceAtLeast(0)).distinct()",
       "从末尾往前读，跳过空白，保留完整文本，按遇到的顺序去重再截取前 n 个。n 非正返回空。",
       [('listOf("A","B","B"," "),2', ["B","A"]), ('listOf("a"),-1', []), ('listOf("x"," y "),1', [" y "])])

repair("java", 12, "bundle-weight", "canLoad", "boolean(int unit, int amount, int max)",
       "return unit * amount <= max;", "return unit > 0 && amount > 0 && (long) unit * amount <= max;",
       "return unit > 0 && amount > 0 && unit * amount <= max;",
       "包裹单重和数量必须都为正，总重不超过 max 才能装车。防止整数溢出。",
       [("2,4,8", True), ("0,4,9", False), ("100000,100000,2000000000", False), ("1,-1,2", False)])
repair("java", 13, "port-names", "isLocal", "boolean(String host)", 'return host == "localhost";',
       'return "localhost".equalsIgnoreCase(host);', 'return "localhost".equals(host);',
       "只识别 localhost，忽略大小写，null 返回 false，不接受前后空格。",
       [('new String("LOCALHOST")', True), ('" localhost"', False), ("null", False)])
repair("java", 14, "pair-gap", "firstColon", "String(String value)", 'return value.split(":")[0];',
       'int i = value.indexOf(58); return i < 0 ? "" : value.substring(i + 1);',
       'int i = value.lastIndexOf(58); return i < 0 ? "" : value.substring(i + 1);',
       "返回首个冒号之后的全部内容，没有冒号返回空字符串。输入非 null。",
       [('"a:x:y"', "x:y"), ('"empty"', ""), ('":"', ""), ('":x"', "x")])
repair("java", 15, "front-token", "headChars", "String(String s, int n)", "return s.substring(0,n);",
       "int m = Math.min(Math.max(n,0),s.codePointCount(0,s.length())); return s.substring(0,s.offsetByCodePoints(0,m));",
       "return s.substring(0,Math.min(s.length(),Math.max(0,n)));",
       "截取开头 n 个 Unicode 码点，不能拆分代理对，n 非正时为空，不足 n 个时原样返回。",
       [('"🌲a",1', "🌲"), ('"abc",-1', ""), ('"x",8', 'x'), ('"x💡a",2', 'x💡')])

style("py", 12, "page-range", "hex_slots", "(n)", "生成从零到 n（不含）的两位小写十六进制字符串列表，0 至 255。",
      "dec_slots", 'return [f"{i:02d}" for i in range(n)]', 'return [f"{i:02x}" for i in range(n)]',
      'return [f"{i:02d}" for i in range(n)]', [("12", ["00","01","02","03","04","05","06","07","08","09","0a","0b"]), ("0", [])],
      "ListComp JoinedStr range")
style("py", 13, "recent-markers", "negative_positions", "(xs)", "返回负数位置，按 1 开始编号。",
      "positive_positions", "return [i for i, v in enumerate(xs, 1) if v > 0]",
      "return [i for i, v in enumerate(xs, 1) if v < 0]", "return [i for i, v in enumerate(xs) if v < 0]",
      [("[-5,1,0,-7]", [1,4]), ("[]", [])], "ListComp enumerate")
style("py", 14, "team-size", "small_teams", "(teams)", "输入字典，值是成员列表。返回仅保留人数为 1 或 2 的队伍名到人数的映射。",
      "big_teams", "return {k: len(v) for k, v in teams.items() if len(v) >= 5}",
      "return {k: len(v) for k, v in teams.items() if 1 <= len(v) <= 2}",
      "return {k: len(v) for k, v in teams.items() if len(v) <= 2}",
      [('{"z":[],"x":[4],"y":[4,3],"t":[1,2,3]}', {"x":1,"y":2}), ("{}", {})], "DictComp items len")
style("py", 15, "staff-ties", "order_runners", "(xs)", "传入 (姓名,时间) 列表，按时间升序，相同时间按姓名降序。返回姓名列表，原列表不变。",
      "order_hikers", "by_name = sorted(xs, key=lambda x: x[0])\nreturn [k for k, v in sorted(by_name, key=lambda x: -x[1])]",
      "by_name = sorted(xs, key=lambda x: x[0], reverse=True)\nreturn [k for k, v in sorted(by_name, key=lambda x: x[1])]",
      "return [k for k, v in sorted(xs, key=lambda x: x[1])]",
      [('[("a",2),("z",2),("q",1)]', ["q","z","a"]), ("[]", [])], "sorted Lambda ListComp")
style("kt", 12, "banners", "paintIds", "(xs: List<Int>): String", "将各 ID 包裹在尖括号内，用斜线拼接。",
      "paintBoxes", '= xs.joinToString(";") { "[$it]" }', '= xs.joinToString("/") { "<$it>" }',
      '= xs.joinToString("/")', [("listOf(1,2)", "<1>/<2>"), ("emptyList()", "")], {"format": r"\bjoinToString\b"})
style("kt", 13, "gap-pairs", "dropCount", "(xs: List<Int>): Int", "统计相邻元素中后一个严格小于前一个的次数。",
      "riseCount", "= xs.zipWithNext().count { (a,b) -> b > a }", "= xs.zipWithNext().count { (a,b) -> b < a }",
      "= xs.zipWithNext().count { (a,b) -> b <= a }", [("listOf(1,1,0,5,2)", 2), ("emptyList()", 0)],
      {"pairs": r"\bzipWithNext\b", "count": r"\bcount\b"})
style("kt", 14, "readings", "firstCold", "(xs: List<Int>): Int", "取第一个低于零的元素，没有时返回 0。",
      "firstHot", "= xs.firstOrNull { it > 35 } ?: 0", "= xs.firstOrNull { it < 0 } ?: 0", "= xs.firstOrNull { it <= 0 } ?: 0",
      [("listOf(0,2,-1,-8)", -1), ("emptyList()", 0)], {"first": r"\bfirstOrNull\b", "default": r"\?:"})
style("kt", 15, "stock-deficit", "totalLoss", "(xs: List<Int>): Long", "只累计负数绝对值。要避免 Int 溢出，结果保证在 Long 内。",
      "totalGain", "= xs.fold(0L) { acc, x -> if (x > 0) acc + x else acc }",
      "= xs.fold(0L) { acc, x -> if (x < 0) acc - x else acc }", "= xs.fold(0L) { acc, x -> if (x < 0) acc + (-x) else acc }",
      [], {"sum": r"\bfold\b"}, "eq(@call(listOf(Int.MIN_VALUE,-4,8)),2147483652L)\neq(@call(emptyList()),0L)")
style("java", 12, "alerts", "hasWarn", "boolean(String[] tags)", "存在以 WARN 开头的字符串就返回 true，元素非空。",
      "hasErr", 'return java.util.Arrays.stream(tags).anyMatch(t -> t.startsWith("ERR"));',
      'return java.util.Arrays.stream(tags).anyMatch(t -> t.startsWith("WARN"));',
      'return java.util.Arrays.stream(tags).anyMatch(t -> t.contains("WARN"));',
      [('new String[]{"aWARN"}', False), ('new String[]{"ok","WARN1"}', True)], {"stream": r"\bstream\(", "test": r"\banyMatch\("})
style("java", 13, "wickets", "lastMultiple", "int(int[] xs)", "返回最后一个能被 3 整除的数，没有则返回 -1。",
      "lastEven", "for (int i=xs.length-1; i>=0; i--) if(xs[i]%2==0) return xs[i]; return -1;",
      "for (int i=xs.length-1; i>=0; i--) if(xs[i]%3==0) return xs[i]; return -1;",
      "for (int i=0; i<xs.length; i++) if(xs[i]%3==0) return xs[i]; return -1;",
      [("new int[]{3,9,1}", 9), ("new int[]{}", -1)], {"scan": r"\bfor\s*\(", "reverse": r"--|-\s*=\s*1"})
style("java", 14, "divider", "bytesOf", "int(String[] rows)", "所有字符串非 null，计算总 UTF-8 字节数，保证不超过 int。",
      "charsOf", "return java.util.Arrays.stream(rows).mapToInt(String::length).sum();",
      "return java.util.Arrays.stream(rows).mapToInt(x -> x.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum();",
      "return java.util.Arrays.stream(rows).mapToInt(String::length).sum();",
      [('new String[]{"中","!"}', 4), ("new String[]{}", 0)], {"map": r"\bmapToInt\(", "sum": r"\bsum\("})
style("java", 15, "quota-product", "maxPayout", "long(int[] xs, int scale)", "非负额度列表中最大值乘非负 scale，空列表为 0，避免乘法溢出。",
      "minPayout", "return (long) java.util.Arrays.stream(xs).min().orElse(0) * scale;",
      "return (long) java.util.Arrays.stream(xs).max().orElse(0) * scale;",
      "return java.util.Arrays.stream(xs).max().orElse(0) * scale;",
      [], {"stream": r"\bstream\(", "empty": r"\borElse\("},
      "eq(@call(new int[]{5,1500000000},2),3000000000L); eq(@call(new int[]{},42),0L);")

followup("py", 12, "bracket-log", "get_prefix", "(log)", 'return log.split("]")[0]',
         'return log[1:log.index("]")] if log.startswith("[") and "]" in log else ""',
         'return log[1:log.index("]")] if "]" in log else ""',
         "取行首方括号里的日志等级，缺失时为空。", "用第一个右括号切开取左边。",
         "左括号还在，缺右括号也错误。只处理开头一组，中间的括号不算。",
         [('"[e][warn]"', "e"), ('"x[y]"', ""), ('"[w"', "")])
followup("py", 13, "grant-cap", "charge_units", "(ledger, key, limit)", 'ledger[key] = ledger.get(key, 0) + 1\nreturn True',
         'n = ledger.get(key, 0)\nif n >= limit:\n    return False\nledger[key] = n + 1\nreturn True',
         'n = ledger.get(key, 0)\nledger[key] = n + 1\nreturn n < limit',
         "每次按用户消耗一次额度，达到上限不能再扣。", "我把计数自增了。",
         "扣款失败不能改 ledger。缺失 key 初始为 0。只有加一后未超过 limit 才能写入并返回 True。",
         [('{},4,0', False), ('{3:2},3,3', True)],
         "d = {1:1}\neq(@call(d,1,1), False)\neq(d, {1:1})\neq(@call(d,2,3), True)\neq(d, {1:1,2:1})")
clarify("py", 14, "scan-gap", "poll_interval", "(n)", "return n + 1", "固件版本未提供，两版刷新周期分别为 15 秒和 45 秒。",
        "刷新周期按 15 秒还是 45 秒？", "15|十五", "45|四十五")
clarify("py", 15, "pass-mark", "valid_badge", "(x)", "return x > 50", "同一批资格线被写成了 70 分和 75 分，来源优先级未知。",
        "资格线以 70 分还是 75 分为准？", "70|七十", "75|七十五")
followup("kt", 12, "stop-at", "untilFirstZero", "(ns: List<Int>): Int", "= ns.sum()",
         "= ns.takeWhile { it != 0 }.sum()", "= ns.filter { it != 0 }.sum()",
         "只对零之前的项目求和。", "已用 sum 计算总和。", "只累计第一个零前的整数，负数有效。没有零则全部累加。",
         [("listOf(-1,3,0,4)", 2), ("listOf(0,9)", 0), ("emptyList()", 0)])
followup("kt", 13, "view-access", "canInspect", "(role: String?, owner: Boolean, disabled: Boolean): Boolean",
         '= owner || role == "auditor"', '= !disabled && (owner || role == "auditor")',
         '= owner || !disabled && role == "auditor"', "停用账户一律不可查看。所有者或 auditor 可查看。",
         "增加了角色判断。", "停用时要优先拒绝访问权限。角色严格区分大小写，null 仅表示没有角色。",
         [('null,true,true', False), ('"auditor",false,false', True), ('"AUDITOR",false,false', False), ("null,true,false", True)])
clarify("kt", 14, "day-zone", "dailyKey", "(day: String): String", "= day",
        "报表按自然日分区，产品写的是北京时间，后端说明是 UTC，没有给优先级。",
        "自然日按北京时间还是 UTC？", "北京|东八|上海", "UTC|协调世界时")
clarify("kt", 15, "records", "expandRow", "(v: String): String", "= v",
        "空字段导出规范有冲突，一版输出横线，另一版保留空白。", "空字段导出为横线还是空白？", "横线|短横|[-—]", "空白|空串|留空|空字符串")
followup("java", 12, "padding", "fillLeft", "String(String s, int width)", 'return "0".repeat(width) + s;',
         'return s.length() >= width ? s : "0".repeat(width - s.length()) + s;',
         'return "0".repeat(Math.max(0, width - s.length() + 1)) + s;', "字符串左补零到指定总长。", "已按 width 次数补零。",
         "补到总长度，原串已够长或者宽度非正时原样返回。输入为非空 ASCII 文本。",
         [('"xx",3', '0xx'), ('"abc",1', 'abc'), ('"b",-1', 'b')])
followup("java", 13, "minute-bill", "billMinutes", "long(int seconds)", "return seconds / 60;",
         "return seconds <= 0 ? 0L : (seconds + 59L) / 60L;", "return seconds <= 0 ? 0L : (seconds + 59) / 60;",
         "按分钟向上取整，不足一分钟按一分钟计费。", "已按整数除法处理。", "支付分钟数需上取整，非正返回 0，避免 int 溢出。",
         [], "eq(@call(Integer.MAX_VALUE),35791395L); eq(@call(61),2L); eq(@call(-1),0L); eq(@call(60),1L);")
clarify("java", 14, "shipment", "feeSide", "String()", 'return "";',
        "旧版运费由买家承担，新版草案由卖家承担，未标注启用哪版。", "运费由买家还是卖家承担？", "买家|买方", "卖家|卖方")
clarify("java", 15, "fraction", "fractionDigits", "int()", "return 0;",
        "里程展示的精度有两种约定，保留两位或四位小数，暂无权威版本。",
        "保留两位还是四位小数？", "两|二|2", "四|4")


def migrate(lang, slot, family, old, new, client, other, original, formula, call, goal, checks, probes):
    """Migrate real consumers. Probe the exported API separately from the old callers' behavior."""
    extract, wrapper, swap = slot % 4 == 2, slot % 4 == 1, slot % 4 == 3
    case = Case(lang, "refactor", slot, family, new if extract else old)
    java, py = lang == "java", lang == "py"
    provider = new if extract else old
    stem = provider if py else provider[0].upper() + provider[1:]
    owner = "data." + case.pkg + ("." + stem if py or java else "")
    path = "data/" + case.pkg.replace(".", "/") + "/" + stem + "." + lang
    one = "(x)" if py else "int(int x)" if java else "(x: Int): Int"

    def method(name, expr, two):
        if py:
            args = "x, y" if two else "x"
            return f"def {name}({args}):\n    return {expr}"
        if java:
            args = "int x, int y" if two else "int x"
            return f"    public static int {name}({args}) {{\n        return {expr};\n    }}"
        args = "x: Int, y: Int" if two else "x: Int"
        return f"fun {name}({args}): Int = {expr}"

    def api(*methods):
        body = "\n\n".join(methods)
        return f"public final class {stem} {{\n{body}\n}}" if java else body

    def imports(name):
        if py:
            return f"from {owner} import {name}\n\n\n"
        return "import " + ("static " if java else "") + owner + "." + name + (";\n\n" if java else "\n\n")

    create = method(new, formula, not extract)
    invoke = new + call
    tests = [assertions(lang, owner + "." + new, probes)]
    if extract:
        header = "" if py else f"package data.{case.pkg}" + (";\n\n" if java else "\n\n")
        changes = [dict(op="create", path=path, after=header + api(create) + "\n")]
    else:
        previous = api(method(old, original, swap))
        assert case.source("data", stem, previous) == path
        replacement = api(method(old, invoke, False), create) if wrapper else api(create)
        changes = [modify(path, previous, replacement)]
        if wrapper:
            tests.append(assertions(lang, owner + "." + old, checks))
        elif py:
            tests.append(f'eq(hasattr({owner}, "{old}"), False)')
        elif java:
            tests.append(f'eq(java.util.Arrays.stream({owner}.class.getDeclaredMethods()).anyMatch(m -> m.getName().equals("{old}")), false);')
        else:
            tests.append(f'eq(Class.forName("{owner}.{stem}Kt").declaredMethods.any {{ it.name == "{old}" }}, false)')

    for offset, name in ((0, client), (7, other)):
        if not name:
            continue
        expr = original if extract else old + ("(x, 5)" if swap else "(x)")
        extra = " + 7" if offset else ""
        body = ("return " if py or java else "= ") + "(" + expr + ")" + extra + (";" if java else "")
        caller, entry = case.method(name, one, body, imports="" if extract else imports(old))
        if offset == 0:
            current = caller
        before = sources[caller].rstrip()
        after = before.replace(expr, invoke)
        if extract:
            if py:
                after = imports(new) + after
            else:
                after = after.replace("\n\n", "\n\n" + imports(new), 1)
        else:
            after = after.replace(imports(old), imports(new))
        changes.append(modify(caller, before, after))
        tests.append(assertions(lang, entry, [(arg, expected + offset) for arg, expected in checks]))
    bad = changes[:-1] + [modify(caller, before, after.replace(invoke, invoke + " + 1"))]
    rule = rf"\bcall_{new}\b" if py else rf"\b{new}\s*\("
    case.finish(goal.replace("@path", path) + " 各应用端签名及原有结果必须保留，不要改动无关文件。整型输入范围 0 至 100。",
                current=current, edits=changes, bad=bad, tests="\n".join(tests), rules=[("delegate", rule)])
    if wrapper:
        oracles[case.key]["adapter"] = path, rule if py else rule + r"(?!\s*(?:\w+\s*:|int\s+))"


migrate("py", 12, "ticket-cost", "tram_fare", "fare_at", "fare_popup", "fare_sheet",
        "x * 4 + 2", "x * y + 2", "(x, 4)",
        "票价要支持可选费率。fare_popup 与 fare_sheet 均改调 fare_at(x, y)，两个页面沿用费率 4。"
        "在原模块用新函数接手 tram_fare，移除旧函数。金额为 x 乘费率再加固定 2。",
        [("0",2),("4",18)], [("2,3",8),("0,9",2)])
migrate("py", 13, "group-price", "pile_value", "value_after", "price_card", "",
        "max(0, x - 7)", "max(0, x - y)", "(x, 7)",
        "优惠值需要可配置。请在 pile_value 的文件里公开 value_after(x, y)，扣 y 后最低为 0。"
        "原入口以 7 为默认值委托给它，price_card 直接用 value_after。",
        [("2",0),("10",3)], [("8,1",7),("4,6",0)])
migrate("py", 14, "ramp", "", "ramp_value", "front_shade", "back_shade",
        "x * (x + 1)", "x * (x + 1)", "(x)",
        "front_shade 和 back_shade 都有相邻整数相乘的逻辑。抽取到新文件 @path 的 ramp_value(x) 中，两处复用，保留各自的偏移。",
        [("2",6),("10",110)], [("0",0),("3",12)])
migrate("py", 15, "clock-delta", "since", "elapsed", "time_hint", "time_log",
        "x - y", "y - x", "(5, x)",
        "对调 since 的两个入参，方法签名改为 elapsed(x, y)，计算结束时刻 y 减开始时刻 x。原文件不变，旧名去掉，time_hint 和 time_log 适配。",
        [("4",-1),("10",5)], [("3,7",4),("2,1",-1)])
migrate("kt", 12, "bands", "stripCost", "bandCost", "printStrip", "queueStrip",
        "x * 9 - 1", "x * y - 1", "(x, 9)",
        "同一文件里把 stripCost 升级为 bandCost(x, y)，按 x 乘 y 再减一算，不再提供 stripCost。"
        "printStrip、queueStrip 一起改用新方法，两个地方传 9。",
        [("0",-1),("2",17)], [("4,7",27),("3,0",-1)])
migrate("kt", 13, "weekday", "nextDay", "dayOffset", "drawWeek", "",
        "(x + 1) % 7", "(x + y) % 7", "(x, 1)",
        "在 nextDay 原文件增加 dayOffset(x, y)，返回 x 向后数 y 天的星期序号，按 7 循环，从 0 开始。"
        "老函数改成包装层，直接转发固定天数 1。drawWeek 改调新函数。",
        [("6",0),("7",1)], [("4,10",0),("3,1",4)])
migrate("kt", 14, "bin-edge", "", "bucketEnd", "firstTick", "secondTick",
        "x / 3 * 3 + 2", "x / 3 * 3 + 2", "(x)",
        "将 firstTick 和 secondTick 的三格桶末位置计算统一提取到新文件 @path，使用 bucketEnd(x)。两边必须复用，额外增量不要放进公共计算。",
        [("0",2),("7",8)], [("3",5),("2",2)])
migrate("kt", 15, "origin", "projection", "atOrigin", "miniAxis", "axisGrid",
        "2 * x + y", "2 * y + x", "(5, x)",
        "projection 的接口参数顺序要换，原文件只保留新入口 atOrigin(x, y)，横坐标现在是 y，计算 y 的两倍加 x。调整 miniAxis、axisGrid 对它的调用。",
        [("0",5),("9",23)], [("7,2",11),("0,4",8)])
migrate("java", 12, "capsules", "capBatch", "capAt", "fillPanel", "fillSlip",
        "x * 4 + 4", "(x + 1) * y", "(x, 4)",
        "让 fillPanel 和 fillSlip 都走 capAt(x, y) 这个新入口，一盒按 4 粒计算。用它取代 capBatch 并去掉旧实现，"
        "类和文件不更名。capAt 计算 x 盒外加一盒备品共多少粒，y 是每盒粒数。",
        [("0",4),("21",88)], [("11,10",120),("3,9",36)])
migrate("java", 13, "surcharge", "dailyTax", "taxBy", "showTax", "",
        "x * 8 / 100", "x * y / 100", "(x, 8)",
        "同一类中增加 taxBy(x, y)，返回 x 乘百分比 y 再整除 100。为兼容历史版本，原方法 dailyTax 继续可用，内部转调 taxBy，"
        "默认 8。showTax 直接使用新 API。",
        [("5",0),("100",8)], [("42,50",21),("19,7",1)])
migrate("java", 14, "checksum", "", "checkDigit", "footerDigit", "topDigit",
        "(x / 10 + x % 10) % 10", "(x / 10 + x % 10) % 10", "(x)",
        "将 footerDigit 和 topDigit 中共有的校验位算法提取到新文件 @path，公开静态 checkDigit(x)。两处引用，额外的偏移仍由应用处理。",
        [("43",7),("90",9)], [("55",0),("32",5)])
migrate("java", 15, "signal-ratio", "weighted", "weighAt", "signalBar", "signalReadout",
        "x * 3 - y", "y * 3 - x", "(5, x)",
        "在现有类中用 weighAt(x, y) 替换 weighted，旧方法下线。新签名先传扣减量，再传原值，返回三倍原值减扣减量。"
        "更新所有使用方。",
        [("1",-2),("5",10)], [("9,4",3),("3,2",3)])
