"""Reduced problem statements written for this plugin, with independent hidden probes."""
from routing.release_bank import change

change("py", "columns", "arg_columns", "(names)",
       "return names.split(',')",
       "columns = [part.strip() for part in names.split(',')]\n"
       "if columns and not columns[-1]:\n    columns.pop()\nreturn columns",
       "return [s.strip() for s in names.split(',') if s]",
       "逗号分隔的参数名两边去空白。允许恰好一个尾逗号，内部空列必须占位。空白输入返回空列表。",
       [("' a ,b, '", ["a", "b"]), ("'x,,y,'", ["x", "", "y"]), ("'  '", []), ("'x,,'", ["x", ""])],
       False, "参数表末尾分隔符误生成空参数", "pytest-dev/pytest/14125")

change("py", "sniff-record", "choose_delimiter", "(line)",
       """return ',' if ',' in line else ';'""",
       """quoted = False
counts = {',': 0, ';': 0}
for ch in line:
    if ch == '"':
        quoted = not quoted
    elif not quoted and ch in counts:
        counts[ch] += 1
return max(counts, key=counts.get)""",
       """return ',' if line.count(',') >= line.count(';') else ';'""",
       "识别一行中双引号外出现次数更多的分隔符，候选为逗号或分号。相等时用逗号。成对双引号表示引号内的转义引号，输入引号始终配平。用一次线性扫描，不使用正则。",
       [("""'a;"b,,c";d'""", ";"), ("""'"a;"";b",,'""", ","), ("''", ","), ("'a,,b;'", ",")],
       True, "探测分隔符时混入引号内的噪声", "python/cpython/154867")

change("py", "duration", "precise_micros", "(days, seconds, micros)",
       "return int((days * 86400 + seconds + micros / 1e6) * 1e6)",
       "return (days * 86400 + seconds) * 1_000_000 + micros",
       "return round(float((days * 86400 + seconds) * 1_000_000 + micros))",
       "把三个有符号整数天、秒、微秒相加，返回精确的总微秒整数。大跨度不能丢失最低位，允许互相抵消。",
       [("999999999, 0, 3", 86399999913600000003), ("-999999999, -1, 1", -86399999913600999999),
        ("0, 1, -1000000", 0), ("-1, 0, 1", -86399999999)],
       True, "大时间量与微秒尾数混合产生浮点舍入", "python/cpython/160807")

change("py", "caption-wrap", "caption_lines", "(text, width)",
       "return [text[i:i + width] for i in range(0, len(text), width)]",
       """rows = []
for word in text.split():
    if rows and len(rows[-1]) + 1 + len(word) <= width:
        rows[-1] += ' ' + word
    else:
        rows.append(word)
return rows""",
       "return text.split()",
       "按空白分词，贪心地把完整单词用单个空格连接为不超过 width 的行。超长单词单独成行，不拆开。不要尾空格或空行，width 为正。",
       [("'a b cdefgh', 4", ["a b", "cdefgh"]), ("'   ', 2", []),
        ("'rust  go c', 4", ["rust", "go c"]), ("'to go', 5", ["to go"])],
       False, "长词换行时多余空白残留在行尾", "python/cpython/139070")

change("py", "platform-gap", "platform_majors", "(latest)",
       "return list(range(latest, 10, -1))",
       "return [m for m in range(latest, 10, -1) if m <= 15 or m >= 26]",
       "return list(range(min(latest, 15), 10, -1))",
       "返回不大于 latest 的平台主版本，按降序列出 11 至 15 和 26 及以上。中间从未发布的主版本需跳过。",
       [("26", [26, 15, 14, 13, 12, 11]), ("27", [27, 26, 15, 14, 13, 12, 11]),
        ("16", [15, 14, 13, 12, 11]), ("10", [])],
       False, "平台版本断代时枚举了未发布的标签", "pypa/packaging/1647",
       failure="从 26 倒序时第二项应是 15，当前返回 25。")

change("py", "preview-set", "drop_releases", "(left, right, left_preview, right_preview)",
       "return [x for x in left if x not in right]",
       "if left_preview != right_preview:\n    return None\nreturn sorted(set(left).difference(right))",
       "return sorted(set(left).difference(right))",
       "计算可用版本列表的差集。两个预发布开关不同必须返回 None；相同则返回左侧独有的整数版本，升序且去重。",
       [("[3], [1], True, False", None), ("[1, 3, 1, 2], [2], True, True", [1, 3]),
        ("[], [], False, True", None), ("[1], [1], False, False", [])],
       True, "不同预发布策略的集合不能直接求差", "pypa/packaging/1306",
       failure="左右策略不一致时应返回 None，目前错误地产生了可发布列表。")

change("py", "fixture-graph", "fixture_chain", "(name, dependencies)",
       "return dependencies.get(name, []) + [name]",
       """done = set()
order = []
def visit(node):
    if node in done:
        return
    done.add(node)
    for parent in dependencies.get(node, []):
        visit(parent)
    order.append(node)
visit(name)
return order""",
       "return list(dict.fromkeys(dependencies.get(name, []) + [name]))",
       "对无环依赖字典按给定顺序做深度优先后序遍历，输出依赖在前的加载列表。共享依赖只加载一次，缺少配置的节点视作叶子，输入不可变。",
       [("'api', {'api':['db'], 'db':['fs']}", ["fs", "db", "api"]),
        ("'s', {'s':['z', 'q'], 'z':['w'], 'q':['w']}", ["w", "z", "q", "s"]),
        ("'x', {}", ["x"]), ("'a', {'a':['b','b']}", ["b", "a"])],
       True, "覆盖配置丢失传递依赖和共享节点顺序", "pytest-dev/pytest/14369",
       failure="api 依赖 db，db 依赖 fs，实际漏了 fs。")

change("py", "expiry", "apply_expiration", "(jar, domain, path, key)",
       "return dict(jar)",
       """out = jar.copy()
out.pop((domain, path, key), None)
return out""",
       "return {scope: v for scope, v in jar.items() if scope[2] != key}",
       "缓存字典使用三元组 (域名, 路径, 名称) 做键。收到过期通知后，返回仅移除精确匹配槽位的新字典，不能误删其他域或路径的同名记录，不能修改输入。",
       [("{('a','/','k'):1}, 'a', '/', 'k'", {}),
        ("{('a','/','k'):3,('b','/','k'):4}, 'a', '/', 'k'", {('b','/','k'):4}),
        ("{('c','/p','x'):9}, 'c', '/', 'x'", {('c','/p','x'):9}),
        ("{}, 'any', '/', 'lang'", {})],
       False, "缓存失效通知没有按完整作用域淘汰旧值", "psf/requests/1290",
       failure="站点 a 在根路径的 k 已过期，却还留在新的缓存中。",
       effects="""original = {('a','/','k'):1}
@call(original, 'a', '/', 'k')
eq(original, {('a','/','k'):1})""")

change("kt", "dsl-escape", "patternLiteral", "(value: String): String",
       r'= value.replace("\"", "\\\"")',
       r'''= buildString {
    for (ch in value) when (ch) {
        '\n' -> append("\\n")
        '\\', '"', '$' -> append('\\').append(ch)
        else -> append(ch)
    }
}''',
       r'= value.replace("\\", "\\\\").replace("\"", "\\\"")',
       "生成普通 Kotlin 字符串字面量内部的文本（不要外层引号）。反斜杠、美元符、双引号前各补一个反斜杠，换行换成反斜杠和字母 n；其他字符原样保留且不得二次转义。",
       [(r'"x\ny"', r"x\ny"), (r'"a\\\""', r'a\\\"'), ('"合计$"', "合计\\$"), ('"b\\\\n"', r"b\\n")],
       True, "模板 DSL 中嵌套转义破坏源字符串", "Kotlin/kotlinx-datetime/664")

change("kt", "peek-loop", "playCursor", "(data: List<Int>, commands: String): List<Int>",
       """{
    val rows = data.iterator()
    return commands.map { if (rows.hasNext()) rows.next() else -1 }
}""",
       """{
    val rows = data.iterator()
    return commands.map {
        if (it == '?') { if (rows.hasNext()) 1 else 0 }
        else if (rows.hasNext()) rows.next() else -1
    }
}""",
       """{
    val rows = data.iterator()
    return commands.map {
        if (rows.hasNext()) rows.next() else if (it == '?') 0 else -1
    }
}""",
       "回放迭代器操作，每个字符输出一个整数。? 只看是否还有记录，有为 1 无为 0，可以连续询问。! 读取并消耗一条，不足时返回 -1。命令只有这两种。",
       [('listOf(9,3), "??!?!?"', [1, 1, 9, 1, 3, 0]), ('emptyList(), "?!?"', [0, -1, 0]),
        ('listOf(7), "!!"', [7, -1]), ('listOf(3), ""', [])],
       True, "多次探测迭代器意外跳过记录", "Kotlin/kotlinx.serialization/2268")

change("kt", "wire-headers", "traceLabels", "(fields: List<Pair<String,String>>, key: String): List<String>",
       "= listOfNotNull(fields.toMap()[key])",
       "= fields.filter { it.first.equals(key, ignoreCase = true) }.map { it.second }",
       "= fields.filter { it.first == key }.map { it.second }.distinct()",
       "按 ASCII 字段名忽略大小写查找所有同名请求头。值可能含逗号或为空，不拆分、不去重，严格按出现顺序返回。",
       [('listOf("T" to "v", "t" to "v", "t" to "a,b"), "t"', ["v", "v", "a,b"]),
        ('listOf("host" to "a"), "h"', []), ('listOf("x" to ""), "X"', [""])],
       False, "多值请求头被单值映射覆盖", "ktorio/ktor/5113")

change("kt", "negative-tag", "decodeSignal", "(tag: Int): String",
       '= listOf("busy", "ready", "held").getOrNull(tag) ?: "unknown"',
       '= when (tag) { -7 -> "busy"; 0 -> "ready"; 5 -> "held"; else -> "unknown" }',
       '= when (kotlin.math.abs(tag)) { 7 -> "busy"; 0 -> "ready"; 5 -> "held"; else -> "unknown" }',
       "线上的状态码是有符号的离散值，不是枚举下标。-7 返回 busy，0 返回 ready，5 返回 held，其他一律 unknown。",
       [("-7", "busy"), ("0", "ready"), ("5", "held"), ("7", "unknown"), ("-5", "unknown")],
       False, "负枚举码被当作数组位置", "Kotlin/kotlinx.serialization/2400")

change("kt", "ordered-prune", "pruneRoster", "(members: List<Int>, removed: Set<Int>): List<Int>",
       "= (members.toSet() - removed).sorted()",
       "= members.filterNot { it in removed }.distinct()",
       "= members.filterNot { it in removed }.sorted()",
       "返回删除指定成员后的新名单，保留首次出现的顺序，成员 ID 不重复且不得改原名单。",
       [("listOf(8,2,4,3,8), setOf(2,3)", [8, 4]), ("emptyList(), emptySet()", []),
        ("listOf(9,9,6), emptySet()", [9, 6]), ("listOf(4), setOf(4)", [])],
       False, "批量剔除后有序集合遍历顺序变化", "Kotlin/kotlinx.collections.immutable/251",
       failure="删除 2 和 3 后应保留 8 在 4 前面。")

change("kt", "null-override", "userQuota", "(quota: Map<String,Int?>, id: String, default: Int): Int",
       "= quota[id] ?: default",
       "= if (id in quota) quota[id] ?: 0 else default",
       "= quota[id] ?: 0",
       "返回成员配额，显式存入 null 表示禁用（0），键缺失才返回 default，已配置整数直接用，包括负数。",
       [('mapOf("a" to null), "a", 17', 0), ('emptyMap(), "b", 8', 8),
        ('mapOf("b" to -1), "b", 42', -1), ('mapOf("x" to 0), "x", 7', 0)],
       True, "显式 null 误触发权限默认配额", "Kotlin/kotlinx.serialization/2456",
       failure="禁用的用户 a 不应继承 17。")

change("kt", "period-sign", "periodMonths", "(period: String): Int",
       """{
    val parts = period.removePrefix("-").removePrefix("P").dropLast(1).split("Y")
    return parts[0].toInt() * 12 + parts[1].toInt()
}""",
       """{
    val parts = period.removePrefix("-").removePrefix("P").dropLast(1).split("Y")
    val months = parts[0].toInt() * 12 + parts[1].toInt()
    return if (period.startsWith("-")) -months else months
}""",
       """{
    val parts = period.replace("P", "").dropLast(1).split("Y")
    return parts[0].toInt() * 12 + parts[1].toInt()
}""",
       "输入始终是可选的前导负号接 P、年份整数、Y、月数整数、M。两个分量各自允许正负号，前导负号对两项合计取反。求总月数，计算不会溢出。",
       [('"-P2Y3M"', -27), ('"P+1Y-2M"', 10), ('"-P-1Y+5M"', 7), ('"P0Y0M"', 0)],
       True, "全局负号漏乘日期的部分分量", "Kotlin/kotlinx-datetime/534",
       failure="负两年三个月的总月数应是 -27。")

change("kt", "url-empty-parts", "keySegments", "(path: String): List<String>",
       '= path.split("/").filter { it.isNotBlank() }',
       '= if (path.isEmpty() || path == "/") emptyList() else path.removePrefix("/").split("/")',
       '= path.trim(\'/\').split("/")',
       "输入只有路径。忽略最多一个开头的 /，保留中间与结尾的空段，空串或单个 / 返回空列表。不解码也不修剪空白。",
       [('"/a//b/"', ["a", "", "b", ""]), ('"//c"', ["", "c"]), ('"/"', []),
        ('""', []), ('"a/%20"', ["a", "%20"])],
       False, "对象存储路径中的空分段被丢弃", "ktorio/ktor/4426",
       failure="a 和 b 中间的空段及末尾的空段都应存在。")

change("java", "wide-decimal", "invoiceDigits", "String(String source)",
       'return source.replaceAll("[^0-9]", "");',
       """StringBuilder out = new StringBuilder();
source.codePoints().filter(Character::isDigit).forEach(out::appendCodePoint);
return out.toString();""",
       """StringBuilder out = new StringBuilder();
for (char c : source.toCharArray()) if (Character.isDigit(c)) out.append(c);
return out.toString();""",
       "按原始顺序提取所有 Unicode 十进制数字（Character.isDigit），包含增补平面。保留字符本身，不转 ASCII，输入非 null。",
       [('"a𝟘,9٢"', "𝟘9٢"), ('"①x五"', ""), ('" ２\\t00"', "２00")],
       False, "按 UTF-16 码元判断遗漏增补平面数字", "apache/commons-lang/1729")

change("java", "range-clamp", "fieldWindow", "String(String value, int start, int length)",
       """if (start >= value.length() || length <= 0) return "";
int left = Math.max(0, start);
int end = Math.max(left, Math.min(left + length, value.length()));
return value.substring(left, end);""",
       """if (start >= value.length() || length <= 0) return "";
int left = Math.max(0, start);
return value.substring(left, left + Math.min(length, value.length() - left));""",
       """int left = Math.min(value.length(), Math.max(0, start));
int right = Math.max(left, Math.min(value.length(), left + length));
return value.substring(left, right);""",
       "截取非 null 字符串。起点最小为 0，从修正后的位置开始最多取 length 个 UTF-16 单位，长度非正或起点越界返回空。极大的正长度也要取到结尾。",
       [('"echo", 2, Integer.MAX_VALUE', "ho"), ('"beta", -2, 2', "be"), ('"x", 1, 10', ""),
        ('"alfa", 1, -8', "")],
       True, "截取终点饱和计算前加法溢出", "apache/commons-lang/1699")

change("java", "union-flag", "appendBadges", "boolean(java.util.Set<String> sink, Iterable<String> incoming)",
       "for (String badge : incoming) sink.add(badge);\nreturn true;",
       "boolean changed = false;\nfor (String badge : incoming) changed |= sink.add(badge);\nreturn changed;",
       "boolean changed = false;\nfor (String badge : incoming) changed = sink.add(badge);\nreturn changed;",
       "把输入中的每一个元素都加入目标集合。返回值仅当成员集合实际有变化时为 true。传入空序列或全重复时返回 false。",
       [('new java.util.HashSet<>(), java.util.List.of("a","a")', True),
        ('new java.util.HashSet<>(), java.util.List.of()', False),
        ('new java.util.HashSet<>(java.util.List.of("s")), java.util.List.of("s")', False)],
       False, "批量并入集合返回最后一项的变更标志", "apache/commons-collections/726",
       effects='var bag = new java.util.HashSet<String>();\n@call(bag, java.util.List.of("m","n","m"));\n'
               'eq(bag, java.util.Set.of("m","n"));')

change("java", "mark-bounds", "readerPosition", "int(String trace, int limit)",
       """int count = 0;
for (char op : trace.toCharArray()) if (op == '+' && count < limit) ++count;
return count;""",
       """int count = 0, mark = 0;
for (char op : trace.toCharArray()) {
    if (op == '+' && count < limit) ++count;
    if (op == 'M') mark = count;
    if (op == 'R') count = mark;
}
return count;""",
       """int count = 0;
for (char op : trace.toCharArray()) {
    if (op == '+' && count < limit) ++count;
    if (op == 'R') count = 0;
}
return count;""",
       "有界读指针从 0 开始，+ 前进一位（最大为非负的 limit），M 保存当前位置，R 恢复最近保存的位置（初始标记是 0）。返回最后的位置，恢复后仍能继续读。",
       [('"++M++++R+", 4', 3), ('"++R+", 8', 1), ('"+M+M+RR", 9', 2), ('"++", 0', 0)],
       True, "重置读取流时计数器没有回到书签", "apache/commons-io/965")

change("java", "utf-offset", "nextColumnByte", "int(String row, String separator)",
       "int p = row.indexOf(separator);\nreturn p < 0 ? -1 : p + separator.length();",
       """int p = row.indexOf(separator);
if (p < 0) return -1;
return row.substring(0, p + separator.length()).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;""",
       "int p = row.indexOf(separator);\nreturn p < 0 ? -1 : row.substring(0, p).getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;",
       "返回非空分隔串第一次完整出现之后的 UTF-8 字节偏移，没找到时返回 -1。行内没有引号转义，两个参数都非 null。",
       [('"存🔶b", "🔶"', 7), ('"xy::::", "::"', 4), ('"a", "|"', -1), ('",z", ","', 1)],
       True, "多字节分隔符造成下列起点偏移", "apache/commons-csv/613",
       failure="存🔶b 中 b 的 UTF-8 偏移应为 7。")

change("java", "centered-pairs", "spreadUnits", "int(int[] sample)",
       """int total = 0;
for (int x : sample) total += x;
double mean = (double)total / sample.length;
double sum = 0;
for (int x : sample) sum += (x - mean) * (x - mean);
return (int)Math.round(sum / sample.length);""",
       """double sum = 0;
for (int x : sample) sum += (double)x - sample[0];
double offset = sum / sample.length;
double square = 0;
for (int x : sample) {
    double delta = ((double)x - sample[0]) - offset;
    square += delta * delta;
}
return (int)Math.round(square / sample.length);""",
       """long total = 0;
for (int x : sample) total += x;
long mean = total / sample.length;
long sum = 0;
for (int x : sample) sum += (x - mean) * (x - mean);
return (int)Math.round((double)sum / sample.length);""",
       "计算非空整数数组的总体方差（除以元素个数），仅对最终方差用 Math.round 四舍五入。值可能接近整数上限，最大值和最小值相差不超过 100。",
       [("new int[]{2000000001,2000000005}", 4), ("new int[]{4,5}", 0),
        ("new int[]{-3,0,4}", 8), ("new int[]{8}", 0)],
       True, "大基值样本均值出现溢出和提前取整", "apache/commons-math/372",
       failure="靠近 20 亿的两数相差 4，方差应为 4。")

change("java", "word-boundary", "paragraphInitials", "String(String text)",
       """StringBuilder result = new StringBuilder();
for (String word : text.split(" +")) if (!word.isEmpty()) result.append(word.charAt(0));
return result.toString();""",
       """StringBuilder result = new StringBuilder();
boolean start = true;
for (int c : text.codePoints().toArray()) {
    if (start && !Character.isWhitespace(c)) result.appendCodePoint(c);
    start = Character.isWhitespace(c);
}
return result.toString();""",
       r'''StringBuilder result = new StringBuilder();
for (String w : text.trim().split("[ \\n]+")) if (!w.isEmpty()) result.append(w.charAt(0));
return result.toString();''',
       "Character.isWhitespace 认定的字符都是分词符。把每个非空词的首个 Unicode 码点按顺序拼接，保留大小写。",
       [(r'"alpha\nBeta"', "aB"), (r'" a\tb\r\nc"', "abc"), ('"蓝　海"', "蓝海"), ('"🚄车"', "🚄"), ('""', "")],
       False, "段落换行未被识别为分词边界", "apache/commons-text/754",
       failure="第二行 Beta 的首字母没有保留。")

change("java", "suppressed", "faultSummary", "String(Exception primary, Exception closing)",
       'return closing != null ? closing.getMessage() : primary == null ? "ok" : primary.getMessage();',
       """if (primary == null) return closing == null ? "ok" : closing.getMessage();
if (closing != null && primary != closing) primary.addSuppressed(closing);
return primary.getMessage();""",
       'return primary != null ? primary.getMessage() : closing != null ? closing.getMessage() : "ok";',
       "有主异常时返回其消息，非空且不同对象的关闭异常应当追加到主异常的 suppressed 列表。没有主异常则返回关闭异常的消息，都为 null 则返回 ok。",
       [('new Exception("a"), new Exception("b")', "a"), ("null, null", "ok"),
        ('new Exception("a"), null', "a"), ('null, new Exception("b")', "b")],
       False, "资源关闭异常覆盖原始失败", "apache/commons-io/949",
       failure="主异常存在且关闭操作也失败时，返回的应是主异常的消息。",
       effects="""var first = new Exception("first");
var last = new Exception("closing");
eq(@call(first, last), "first");
eq(first.getSuppressed().length, 1);
eq(first.getSuppressed()[0], last);
eq(@call(first, first), "first");
eq(first.getSuppressed().length, 1);""")
