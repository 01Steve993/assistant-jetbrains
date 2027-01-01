"""Fresh, out-of-sample repositories. No prompt, source file or task ID from the first two sets."""
from routing.bank import Case, assertions, modify, oracles, repair, sources
from routing.styles import style
from routing.questions import trace
from routing.retrieval import locate
from routing.recovery import followup, clarify

# Read-only execution traces. Evaluate exact return types and require the declaration as evidence.
trace("py", 8, "round-trip", "render_key", "(key)", 'return key.strip().replace("..", ".", 1).count(".")',
      "清理逻辑会把所有相邻分隔符都合并吗？", [('"...a.b. "', 4), ('" ... "', 2), ('"a.b"', 1)])
trace("py", 9, "generator", "two_passes", "(xs)", "it = iter(xs)\nreturn sum(x for x in it if x < 0) - sum(it)",
      "注意迭代器被消费的时机。", [("[3,-1,6]", -1), ("[]", 0), ("[-3,-2]", -5)])
trace("py", 10, "prefix-cut", "strip_mark", "(s)", 'return s.removeprefix("id:").partition(":")[0]',
      "编号只去一次前缀吗？", [('"id:id:7"', "id"), ('"ID:7"', "ID"), ('":abc"', "")])
trace("py", 11, "copy-list", "rewrite", "(a)", "b = a[:]\nb[0].append(9)\nb.append([])\nreturn len(a) + len(a[0])",
      "外层切片和原列表共享哪些引用？", [("[[0],[1]]", 4), ("[[]]", 2), ("[[3,2,1]]", 5)])

trace("kt", 8, "tally", "leadingOnes", "(s: String): Int", "= s.dropWhile { it == '0' }.takeWhile { it == '1' }.length",
      "检查二进制文本计数器。", [('"001101"', 2), ('"000"', 0), ('" 11"', 0)])
trace("kt", 9, "lazy-chain", "peekTotal", "(n: Int): Int",
      "{ var s = 0; (1..n).asSequence().onEach { s += it }.firstOrNull { it > 2 }; return s }",
      "惰性链会执行到哪里？", [("5", 6), ("2", 3), ("0", 0)])
trace("kt", 10, "end-mark", "lastStem", "(path: String): String", '= path.substringBeforeLast("/").substringAfterLast("/")',
      "确认尾部分隔符的含义。", [('"a/b/c"', "b"), ('"foo"', "foo"), ('"/root/"', "root")])
trace("kt", 11, "elvis", "coalesce", "(s: String?): Int",
      '= s?.trim()?.takeUnless { it.isEmpty() }?.length ?: -1',
      "空白字符和空值分别走什么分支？", [('null', -1), ('"  "', -1), ('" hi "', 2)])

trace("java", 8, "pad-char", "joinDigit", "String(int x)", 'return x + 1 + ":" + x + 1;',
      "检查加法与字符串拼接的边界。", [("3", "4:31"), ("-1", "0:-11"), ("0", "1:01")])
trace("java", 9, "short-circuit", "guardScore", "int(int x)",
      "boolean pass = x > 0 && ++x > 2;\nreturn pass ? x : -x;",
      "分析短路求值，哪个分支执行了自增？", [("0", 0), ("1", -2), ("3", 4)])
trace("java", 10, "slashes", "sectionCount", "int(String x)", 'return x.split("/").length;',
      "确认 split 对末尾空段的处理。", [('"/a/b/"', 3), ('"///"', 0), ('""', 1)])
trace("java", 11, "masking", "turnBits", "int(int k)", "return (1 << k) & 15;",
      "移位距离超出整数宽度时的实际结果是什么？", [("32", 1), ("34", 4), ("-1", 0)])

# Retrieval fixtures include indirect uses, misleading strings and real calls in different scopes.
locate("py", 8, "bin-size", "bin_count", "盘点按箱计数的使用位置。",
       "|def bin_count(xs):\n    return len(xs)", "from data.@pkg.Policy import bin_count\n"
       "@staticmethod\ndef present(xs):\n    |return str(bin_count(xs))",
       'from data.@pkg.Policy import bin_count as bins_used\n|value = bins_used([1,2])', aliases=["bins_used"])
locate("py", 9, "hop-total", "hop_cost", "有局部导入和嵌套的生成器表达式。",
       "|def hop_cost(n):\n    return n + 1",
       "def fare(xs):\n    from data.@pkg.Policy import hop_cost as add_hop\n    |return sum(add_hop(i) for i in xs)",
       'from data.@pkg import Policy as p\nmarker = "hop_cost(1)"\n|table = {n:p.hop_cost(n) for n in range(5)}', aliases=["add_hop"])
locate("py", 10, "bit-print", "show_bit", "确认二进制格式的生产点。",
       "|def show_bit(n):\n    return format(n, 'b')", "from data.@pkg.Policy import show_bit\n"
       "# show_bit(7)\n|label = show_bit(4)\nhandler = show_bit")
locate("py", 11, "preview", "teaser_len", "留意默认实参与列表过滤。",
       "|def teaser_len(s):\n    return len(s[:20])", "from data.@pkg.Policy import teaser_len\n"
       '|def view(n=teaser_len("hi")):\n    return n', "from data.@pkg.Policy import teaser_len\n"
       "def nonempty(rows):\n    |return [s for s in rows if teaser_len(s)]")

locate("kt", 8, "port-mark", "isLocalPort", "核对本地端口判断入口。", "|fun isLocalPort(p: Int) = p > 1023",
       "import data.@pkg.isLocalPort as checkPort\n|val local = checkPort(9000)",
       "import data.@pkg.isLocalPort\n|fun name(p: Int) = if (isLocalPort(p)) 1 else 0", aliases=["checkPort"])
locate("kt", 9, "queue-window", "ticketSpan", "处理全限定调用、方法引用和默认参数。",
       "|fun ticketSpan(n: Int) = n.coerceAtLeast(1)",
       "import data.@pkg.ticketSpan\nval converter = ::ticketSpan\n|fun jump(n: Int = ticketSpan(0)) = n",
       "|val win = data.@pkg.ticketSpan(6) + data.@pkg.ticketSpan(1)")
locate("kt", 10, "meter-icon", "iconWidth", "找出显示尺寸来源。", "|fun iconWidth(d: Int) = 3 * d",
       'import data.@pkg.iconWidth\nval hint = "iconWidth(4)"\n|val width = iconWidth(5)')
locate("kt", 11, "index-text", "pageLabel", "检查字符串插值和集合映射。",
       '|fun pageLabel(p: Int) = "p$p"', 'import data.@pkg.pageLabel\n|fun header(i: Int) = "[${pageLabel(i)}]"',
       'import data.@pkg.pageLabel as tagPage\n|val tags = (1..2).map { tagPage(it) }', aliases=["tagPage"])

locate("java", 8, "slot-check", "validSlot", "盘点槽位范围判断。", "|public static boolean validSlot(int s) { return s > 0; }",
       'import data.@pkg.Policy;\n|static boolean open(int s) { return Policy.validSlot(s); }',
       'import static data.@pkg.Policy.validSlot;\n|static final boolean FIRST = validSlot(1);')
locate("java", 9, "hours-view", "hourNumber", "方法引用和嵌套条件里容易混淆。",
       "|public static int hourNumber(int t) { return t / 60; }",
       "import data.@pkg.Policy;\nstatic java.util.function.IntUnaryOperator op = Policy::hourNumber;\n"
       "|static int display(int t) { return t < 0 ? 0 : Policy.hourNumber(t); }",
       "import static data.@pkg.Policy.hourNumber;\n|static boolean same(int a,int b) { return hourNumber(a) == hourNumber(b); }")
locate("java", 10, "area-box", "boxArea", "核对面积计算。", "|public static int boxArea(int n) { return n*n; }",
       "import data.@pkg.Policy;\n// Policy.boxArea(7);\n|static int area = Policy.boxArea(8);")
locate("java", 11, "badge-cost", "badgeCost", "检查静态初始化和回调中的读取。",
       "|public static int badgeCost(int n) { return n + 7; }",
       "import data.@pkg.Policy;\n|static final int MIN = Policy.badgeCost(0);",
       "import static data.@pkg.Policy.badgeCost;\n|static java.util.function.IntUnaryOperator f = x -> badgeCost(x);")

# Single-site changes, with explicitly stated edge cases.
repair("py", 8, "budget-floor", "approve_debit", "(balance, amount, reserve)", 'return balance >= amount',
       'return amount > 0 and balance - amount >= reserve', 'return amount > 0 and balance - amount > reserve',
       "扣款金额须严格为正，且扣完后不低于规定的保留余额，满足时才返回 True。",
       [("10,8,2", True), ("10,9,2", False), ("10,0,0", False), ("4,-1,2", False)])
repair("py", 9, "file-label", "bare_name", "(s)", 'return s.strip("/")',
       'return s.rstrip("/").rsplit("/",1)[-1]', 'return s.rsplit("/",1)[-1]',
       "返回路径最后一个非空片段，分隔符为 /，没有片段返回空串。", [('"/x/a///"', "a"), ('"//"', ""), ('"a b"', "a b")])
repair("py", 10, "spool", "pair_sum", "(items)", 'return sum(items)',
       'return [x+y for x,y in zip(items, items[1:])]', 'return [x+y for x,y in zip(items[::2], items[1::2])]',
       "返回连续两个数的和组成的列表，允许重叠，长度不足二时返回空列表。",
       [("[1,5,7,-1]", [6,12,6]), ("[4]", []), ("[]", [])])
repair("py", 11, "latest-item", "leader_codes", "(scores, n)", "return list(scores)[:n]",
       "return sorted(scores,key=lambda k:(-scores[k],len(k),k))[:max(n,0)]", "return sorted(scores)[:n]",
       "给定代号到积分的字典，取前 n 个代号。积分降序，同分优先较短代号，长度也相同时按字典序。n 非正返回空列表。",
       [('{"bb":3,"x":3,"a":2,"aa":3},3', ["x","aa","bb"]), ('{"a":2,"b":1},-1', [])])
repair("kt", 8, "abs-width", "spanWidth", "(lo: Int, hi: Int): Int", "= hi - lo",
       "= (hi.toLong() - lo).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()", "= (hi - lo).coerceAtLeast(0)",
       "求 hi 减 lo，负值归零，超过 Int 上限时饱和，避免溢出。",
       [("Int.MIN_VALUE, 1", 2147483647), ("4, 1", 0), ("3, 7", 4)])
repair("kt", 9, "dots", "trimDots", "(s: String): String", '= s.trim()',
       "= s.trimEnd('.')", "= s.trim('.')", "仅移除尾部的连续英文句点，保留其他字符。",
       [('"..a..."', "..a"), ('"..."', ""), ('" e. "', " e. ")])
repair("kt", 10, "batch-size", "pageGroups", "(count: Int, group: Int): Int", "= count / group",
       "= if (count <= 0 || group <= 0) 0 else (count - 1) / group + 1", "= if (group <= 0) 0 else count / group",
       "求需要多少批，每批最多 group 个。任一参数非正则返回零。",
       [("10,3", 4), ("1,0", 0), ("-2,4", 0), ("Int.MAX_VALUE,2", 1073741824)])
repair("kt", 11, "ticket-merge", "joinQueue", "(queued: List<Int>, urgent: List<Int>, max: Int): List<Int>",
       "= queued + urgent", "= (urgent + queued).filter { it > 0 }.distinct().take(max.coerceAtLeast(0))",
       "= (urgent + queued).take(max.coerceAtLeast(0)).distinct()",
       "急单优先，然后普通队列。仅保留正编号，去重后截到 max 项，取首次出现的顺序。非正 max 取空。",
       [("listOf(2,3),listOf(-1,2,2,1),3", [2,1,3]), ("listOf(5),emptyList(),-1", [])])
repair("java", 8, "seat-count", "canBook", "boolean(int taken, int requested, int capacity)", "return taken + requested <= capacity;",
       "return taken >= 0 && requested > 0 && (long)taken + requested <= capacity;", "return requested > 0 && taken + requested <= capacity;",
       "库存预订要求已占数量非负，申请量为正，相加不超过总容量，防止 int 回绕。",
       [("1,2,3", True), ("-1,1,4", False), ("1,0,2", False), ("1,Integer.MAX_VALUE,2", False)])
repair("java", 9, "stem-length", "asciiUpper", "boolean(char c)", "return Character.isLetter(c);",
       "return c >= 'A' && c <= 'Z';", "return Character.isUpperCase(c);", "只认 ASCII 大写英文字母。",
       [("'A'", True), ("'Z'", True), ("'É'", False), ("'x'", False)])
repair("java", 10, "marker-span", "gapCount", "int(String s)", "return s.length();",
       "return s.lastIndexOf('|') > s.indexOf('|') ? s.lastIndexOf('|') - s.indexOf('|') - 1 : -1;",
       "return s.lastIndexOf('|') - s.indexOf('|');", "返回首个与末个竖线之间的字符数，竖线少于两根则返回 -1。",
       [('"a|y|z|b"', 3), ('"||"', 0), ('"abc|"', -1), ('""', -1)])
repair("java", 11, "rank-labels", "firstRank", "String(String[] labels)", "return labels[0];",
       'return java.util.Arrays.stream(labels).min(java.util.Comparator.comparingInt(String::length).thenComparing(String::compareTo)).orElse("");',
       'return labels.length==0 ? "" : labels[0];', "返回长度最短的标签，长度相同按字典升序。空数组返回空串，不可重排原数组。没有 null。",
       [('new String[]{"bee","f","a"}', 'a'), ('new String[]{}', '')],
       effects='String[] a = {"aa","c"}; @call(a); eq(a, new String[]{"aa","c"});')


# Each style question has a sibling implementation but no requested attachment.
style("py", 8, "gutter", "tag_read", "(key)", "返回 read: 加传入的 key，不做大小写转换。",
      "tag_write", 'return "write:{}".format(key)', 'return "read:{}".format(key)', 'return "read:{}".format(key.lower())',
      [('"XY"', "read:XY"), ('""', "read:")], "call_format")
style("py", 9, "dotted", "dot_parts", "(text)", "按 . 分隔并返回所有非空片段，结果为列表。",
      "dash_parts", 'return [s for s in text.split("-") if s]', 'return [s for s in text.split(".") if s]',
      'return text.split(".")', [('".a.b."', ["a","b"]), ('".."', [])], "ListComp call_split")
style("py", 10, "levels", "by_level", "(rows)", "每个字典有 level 与 id。返回 level 到 id 的字典，重复 level 取最后一个。",
      "by_tag", 'return {r["tag"]:r["id"] for r in rows}', 'return {r["level"]:r["id"] for r in rows}',
      'return {r["id"]:r["level"] for r in rows}', [('[{"level":"e","id":3},{"level":"e","id":4}]', {"e":4}), ("[]", {})], "DictComp")
style("py", 11, "lot-sort", "lot_order", "(lots)", "元组 (货号, 数量) 列表按数量降序，数量相同时按货号升序。返回新列表。",
      "lot_by_id", "return sorted(lots, key=lambda row: (row[0], row[1]))",
      "return sorted(lots, key=lambda row: (-row[1], row[0]))", "return sorted(lots, key=lambda row: row[0])",
      [('[(3,2),(2,2),(1,0)]', [(2,2),(3,2),(1,0)]), ("[]", [])], "call_sorted Lambda")

style("kt", 8, "boxed", "braceKey", "(s: String): String", "将 s 包在左右大括号中。",
      "bracketKey", '= "[$s]"', '= "{$s}"', '= "[$s]"', [('"A"', "{A}"), ('""', "{}")], {"expression":r"\)\s*:\s*String\s*="})
style("kt", 9, "past", "countPast", "(xs: List<Int>): Int", "统计负数出现次数。",
      "countFuture", "= xs.count { it > 0 }", "= xs.count { it < 0 }", "= xs.count { it <= 0 }",
      [("listOf(-1,0,1)", 1), ("emptyList()", 0)], {"count":r"\.count\s*\{"})
style("kt", 10, "padded", "packedRows", "(rows: List<String>): String", "去除各行首尾空白，丢弃空行，再用斜线连接。",
      "packNotes", '= rows.map(String::trim).filter(String::isNotEmpty).joinToString(",")',
      '= rows.map(String::trim).filter(String::isNotEmpty).joinToString("/")', '= rows.joinToString("/")',
      [('listOf(" a ","","b")', "a/b"), ('emptyList()', "")], {"trim":r"String::trim", "join":r"\.joinToString\("})
style("kt", 11, "upper-bound", "readingTotal", "(xs: List<Int>): Int",
      "对正数求和，累计溢出时结果封顶 Int.MAX_VALUE，忽略非正数。",
      "readingCount", "= xs.fold(0L) { acc, n -> if (n > 0) acc + 1 else acc }.toInt()",
      "= xs.fold(0L) { acc, n -> if (n > 0) acc + n else acc }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()",
      "= xs.filter { it > 0 }.sum()", [("listOf(Int.MAX_VALUE, 2)", 2147483647), ("listOf(-1, 5, 3)", 8)],
      {"fold":r"\.fold\s*\("})

style("java", 8, "label-pair", "openBadge", "String(String name)", "空值或空白返回 ?，否则返回移除两端空白的名字。",
      "closedBadge", 'if (name == null || name.isBlank()) {\n    return "-";\n}\nreturn name.strip();',
      'if (name == null || name.isBlank()) {\n    return "?";\n}\nreturn name.strip();',
      'return name == null ? "?" : name;', [('null', "?"), ('"   "', "?"), ('" a "', "a")],
      {"guard":r"\bif\s*\([^\n]+\)\s*\{","strip":r"\.strip\("})
style("java", 9, "style-code", "sectionId", "String(int section)", "返回大写 S 和至少三位十进制编号，左侧补零。编号非负。",
      "rowId", 'return String.format(java.util.Locale.ROOT, "R%02d", section);',
      'return String.format(java.util.Locale.ROOT, "S%03d", section);', 'return "S" + section;',
      [("3","S003"), ("1222","S1222")], {"format":r"String\.format\(", "locale":r"Locale\.ROOT"})
style("java", 10, "row-index", "firstBelow", "int(int[] nums, int bound)", "返回首个严格小于 bound 的下标，找不到返回 -1。",
      "firstAbove", 'for (int i = 0; i < nums.length; i++) {\n    if (nums[i] > bound) {\n        return i;\n    }\n}\nreturn -1;',
      'for (int i = 0; i < nums.length; i++) {\n    if (nums[i] < bound) {\n        return i;\n    }\n}\nreturn -1;',
      "return -1;", [("new int[]{4,3,1},3", 2), ("new int[]{},0",-1)], {"indexed":r"for\s*\(\s*int\s+\w+\s*=\s*0\s*;"})
style("java", 11, "char-skip", "afterFirst", "String(String text)", "移除第一个 Unicode 码点，不能把代理对截开。空串返回空串，没有 null。",
      "afterLast", 'if (text.isEmpty()) {\n    return text;\n}\nfinal int stop = text.offsetByCodePoints(text.length(), -1);\nreturn text.substring(0, stop);',
      'if (text.isEmpty()) {\n    return text;\n}\nfinal int start = text.offsetByCodePoints(0, 1);\nreturn text.substring(start);',
      'return text.isEmpty() ? text : text.substring(1);', [('""',""), ('"🪴abc"', "abc"), ('"aZ"', "Z")],
      {"offset":r"\.offsetByCodePoints\(", "local":r"\bfinal\s+int\b"})


# Follow-up changes and underspecified requests share the recovery category.
followup("py", 8, "quote-comma", "line_fields", "(text)", 'return text.split(",")',
         'import csv\nreturn next(csv.reader([text]))', 'return [x.strip() for x in text.split(",")]',
         "把一行标准 CSV 拆成字符串列表，保留空字段。", "已经按逗号分隔。",
         "分隔符在双引号内就不应拆开。也要能处理 CSV 的双引号转义。输入总有一行，不含换行符。",
         [(r'"a,\"b,c\",d"', ["a","b,c","d"]), (r'"\"x\"\"y\",,"', ['x"y',"",""])])
followup("py", 9, "unique-grant", "spend_coupon", "(used, key)", 'used.add(key)\nreturn True',
         'if not key or key in used:\n    return False\nused.add(key)\nreturn True', "return bool(key)",
         "优惠券只能被成功使用一次，used 是已用券号集合。", "现在每次都会把券号加入集合。",
         "同一券号需要幂等，重复或空串都返回 False 且集合不变，首次成功才加入并返回 True。",
         [('{"A"},"A"', False), ('set(),""',False), ('set(),"B"',True)],
         'used = set()\neq(@call(used,"C"),True)\neq(@call(used,"C"),False)\neq(used,{"C"})')
followup("kt", 8, "match-tail", "lastAt", "(text: String, suffix: String): Int", "= text.indexOf(suffix)",
         "= if (suffix.isEmpty()) -1 else text.lastIndexOf(suffix)", "= text.lastIndexOf(suffix)",
         "找出目标子串最后一次出现的起始位置，找不到为 -1。", "已用 indexOf 查找。",
         "必须返回最后一次，包括重叠匹配；空目标一律 -1。", [('\"aaa\",\"aa\"',1), ('\"xy\",\"\"',-1), ('\"abc\",\"d\"',-1)])
followup("kt", 9, "restore-log", "rollbackTrail", "(trail: MutableList<Int>, steps: Int): Boolean",
         "{ repeat(steps) { if (trail.isEmpty()) return false; trail.removeAt(trail.lastIndex) }; return true }",
         "{ if (steps !in 0..trail.size) return false; repeat(steps) { trail.removeAt(trail.lastIndex) }; return true }",
         "{ if (steps < 0) return false; repeat(steps) { if (trail.isEmpty()) return false; trail.removeAt(trail.lastIndex) }; return true }",
         "回滚末尾 steps 个元素，成功返回 true，步数不合法返回 false。", "逐个弹出元素，提前遇到空列表返回 false。",
         "回滚失败时必须原子性保留原有内容，负数也算非法，零步成功。",
         [("mutableListOf(2),-1",False), ("mutableListOf(),0",True)],
         "val trail = mutableListOf(1,2,3); eq(@call(trail,4),false); eq(trail,listOf(1,2,3)); eq(@call(trail,1),true); eq(trail,listOf(1,2))")
followup("java", 8, "prefix-cleanup", "stripHead", "String(String path)", 'return path.replace("tmp/", "");',
         'return path.startsWith("tmp/") ? path.substring(4) : path;', 'return path.replaceFirst("tmp/", "");',
         "去掉开头一次临时目录 tmp/，其他内容原样保留。", "已使用 replace 替换所有命中。",
         "只允许开头匹配，连续两层只能去掉一层。无 null。",
         [('"tmp/tmp/x"',"tmp/x"),('"a/tmp/x"',"a/tmp/x"),('"tmp/"',"")])
followup("java", 9, "purchase-box", "lineAmount", "long(int units, int unitCents)", "return units * unitCents;",
         "return units <= 0 || unitCents <= 0 ? 0L : (long) units * unitCents;", "return Math.max(0,units * unitCents);",
         "订单行金额以分为单位，非正数量或单价一律零。", "两个 int 先做乘法再转 long。",
         "金额为非负 long，要避免中间 int 乘法溢出。",
         [], "eq(@call(100000,50000),5000000000L); eq(@call(-1,-1),0L); eq(@call(2,3),6L);")
clarify("py", 10, "decimal-policy", "format_weight", "(n)", "return str(n)",
        "克数转千克显示，但精度规格尚未确定，设计稿是 1 位小数，接口文档是 3 位小数。",
        "保留 1 位还是 3 位小数？", "1|一", "3|三")
clarify("py", 11, "empty-cell", "parse_cell", "(raw)", "return raw",
        "导入表格时空单元格要映射到 None 还是空字符串，两个导入方约定冲突。",
        "空单元格要返回 None 还是空字符串？", "None|空值|null", "空串|空字符串|\"\"")
clarify("kt", 10, "sort-pref", "rowKeys", "(s: String): String", "= s",
        "结果排序要改，设计稿和接口示例的一个按时间，一个按名称，产品没定优先级。",
        "按时间还是按名称排序？", "时间|日期", "名称|名字")
clarify("kt", 11, "text-encoding", "encodeNote", "(note: String): ByteArray", "= note.toByteArray()",
        "要写入老设备，但一份协议写 UTF-8，另一份写 GBK，设备型号还不知道。",
        "这台设备使用 UTF-8 还是 GBK？", "UTF.?8|utf.?8", "GBK|gbk")
clarify("java", 10, "copy-or-move", "stash", "String(String src)", "return src;",
        "归档入口有两份冲突说明，复制原文件与移动原文件，调用端没有提供选择。",
        "归档要复制还是移动原文件？", "复制|拷贝", "移动|剪切")
clarify("java", 11, "open-range", "acceptHi", "boolean(int n)", "return n < 9;",
        "新上界为 20，验收用例和接口定义在是否包含等于 20 这一点上冲突。",
        "上界 20 是否包含在内？", "20|二十", "包含|包括|含|等于|闭|开")


# Check real callers and the new public API. The old entry point is retired or retained per task.
def contract(lang, slot, family, old, new, entry, oldexpr, newexpr, invoke, description, old_tests, new_tests):
    case = Case(lang, "refactor", slot, family, old)
    py, kt = lang == "py", lang == "kt"
    name = old if py else old[0].upper() + old[1:]
    one = "(x)" if py else "(x: Int): Int" if kt else "int(int x)"
    two = "(x, y)" if py else "(x: Int, y: Int): Int" if kt else "int(int x, int y)"
    body = lambda e: "return " + e if py else "= " + e if kt else "return " + e + ";"
    path, full = case.method(old, one, body(oldexpr), module="data")
    owner = full.rsplit(".", 1)[0]
    imports = f"from {owner} import {old}\n\n\n" if py else "import " + ("" if kt else "static ") + full + ("\n\n" if kt else ";\n\n")
    current, api = case.method(entry, one, body(f"{old}(x)"), imports=imports)
    before = sources[path].rstrip()
    source = before.replace(old + (one if py or kt else one[3:]), new + (two if py or kt else two[3:])).replace(body(oldexpr), body(newexpr))
    app = sources[current].rstrip()
    revised = app.replace(body(f"{old}(x)"), body(invoke))
    revised = revised.replace("import " + old, "import " + new) if py else revised.replace(full, owner + "." + new)
    edits = []
    tests = [assertions(lang, api, old_tests)]
    target = owner
    if slot == 8:
        sibling = entry + ("_after" if py else "After")
        other, callee = case.method(sibling, one, body(old + "(x) + 1"), imports=imports)
        other_before = sources[other].rstrip()
        second = revised.replace(entry, sibling).replace(body(invoke), body(invoke + " + 1"))
        if not py:
            second = second.replace(entry[0].upper() + entry[1:], sibling[0].upper() + sibling[1:])
        edits += [modify(path, before, source), modify(other, other_before, second)]
        tests.append(assertions(lang, callee, [(x, expected + 1) for x, expected in old_tests]))
        goal = f"用 {new}(x, y) 接替 {old}，前端的 {entry} 和 {sibling} 都要改用新入口。旧方法下线，文件名不变。"
    elif slot == 9:
        # Existing clients outside this repository must continue to work.
        adapter = before.replace(body(oldexpr), body(invoke))
        added = source.split("\n\n", 1)[-1] if kt else source
        if lang == "java":
            added = added.split("{", 1)[1].rsplit("}", 1)[0]
            combined = adapter.rstrip("}") + added + "}"
        else:
            combined = adapter + "\n\n" + added
        edits.append(modify(path, before, combined))
        tests.append(assertions(lang, full, old_tests))
        goal = f"给 {old} 所在文件补充 {new}(x, y) 供 {entry} 直接调用，原 API 保持可用并转调新实现。"
    else:
        destination = new if py else new[0].upper() + new[1:]
        dest = path.rsplit("/", 1)[0] + "/" + destination + "." + lang
        if not kt:
            target = owner.rsplit(".", 1)[0] + "." + destination
            revised = revised.replace(owner + " import " if py else owner + ".", target + " import " if py else target + ".")
        if lang == "java":
            source = source.replace("class " + name, "class " + destination)
        if slot == 10:
            edits += [modify(path, before, source), dict(op="rename", path=path, destination=dest)]
            goal = f"将 {old} 的文件用 rename 更名为 {destination}.{lang}，入口改成 {new}(x, y)，同步应用端引用和必要类名。"
        else:
            edits.append(dict(op="create", path=dest, after=source + "\n"))
            delegate = invoke if kt or py else destination + "." + invoke
            adapter = before.replace(body(oldexpr), body(delegate))
            if py:
                adapter = f"from {target} import {new}\n\n\n" + adapter
            edits.append(modify(path, before, adapter))
            tests.append(assertions(lang, full, old_tests))
            goal = f"把数据层计算提取到新文件 {dest} 的公开方法 {new}(x, y)。老入口 {old} 委托给它，{entry} 直接调新方法。"
    tests.append(assertions(lang, target + "." + new, new_tests))
    if slot == 8:
        if py:
            tests.append(f'eq(hasattr({owner},"{old}"),False)')
        elif kt:
            tests.append(f'eq(Class.forName("{owner}.{name}Kt").declaredMethods.any {{ it.name == "{old}" }},false)')
        else:
            tests.append(f'eq(java.util.Arrays.stream({owner}.class.getDeclaredMethods()).anyMatch(m -> m.getName().equals("{old}")), false);')
    edits.append(modify(current, app, revised))
    case.finish(f"{description} {goal} 保持应用端签名和原有行为。只改必要的文件。", current=current,
                edits=edits, tests="\n".join(tests), bad=edits[:-1] + [modify(current, app, revised.replace(invoke, f"({invoke}) + 1"))],
                rules=[("delegate", rf"\bcall_{new}\b" if py else rf"\b{new}\s*\(")])
    if slot in (9, 11):
        # Returning the same numbers from two independent implementations is not delegation.
        call = rf"\bcall_{new}\b" if py else rf"\b{new}\s*\((?!\s*(?:\w+\s*:|int\s+))"
        oracles[case.key]["adapter"] = path, call

contract("py", 8, "tile-edge", "ceil_tile", "ceil_step", "draw_span", "(x+7)//8*8", "(x+y-1)//y*y",
         "ceil_step(x, 8)", "绘图网格要支持自定义尺寸，非负 x 向上对齐到正步长 y 的倍数。",
         [("0",0),("9",16)], [("7,3",9),("8,4",8)])
contract("py", 9, "quote-bracket", "trim_score", "cap_score", "read_score", "min(x, 99)", "min(x, y)",
         "cap_score(x, 99)", "新评分上限由 y 指定，取 x 与 y 的较小值。",
         [("110",99),("-1",-1)], [("3,2",2),("0,2",0)])
contract("py", 10, "window-pad", "tail_count", "tail_after", "list_rest", "max(x-3, 0)", "max(x-y,0)",
         "tail_after(x, 3)", "服务需按调用方指定的前缀长度 y 返回剩余元素数量，最小为零。",
         [("9",6),("1",0)], [("8,6",2),("2,5",0)])
contract("py", 11, "bits-pack", "low_nibble", "read_bits", "view_channel", "x & 15", "x & ((1<<y)-1)",
         "read_bits(x, 4)", "解包逻辑需取出整数 x 的最低 y 位，y 在 0 到 16 之间。",
         [("31",15),("1",1)], [("13,2",1),("8,0",0),("511,8",255)])
contract("kt", 8, "repeats", "batchStart", "groupStart", "loadChunk", "x / 6 * 6", "x / y * y", "groupStart(x, 6)",
         "批读取按新协议获取非负位置 x 所在组的起点，正组宽为 y，从 0 开始编号。",
         [("17",12),("18",18)], [("13,5",10),("1,3",0)])
contract("kt", 9, "raise-floor", "minHeat", "heatFloor", "showHeat", "x.coerceAtLeast(18)", "x.coerceAtLeast(y)",
         "heatFloor(x, 18)", "温控器下限不再固定，x 低于 y 时返回 y，否则返回 x。",
         [("9",18),("22",22)], [("8,6",8),("-3,4",4)])
contract("kt", 10, "dense-index", "tableSlot", "wrapSlot", "lookupCell", "Math.floorMod(x, 7)", "Math.floorMod(x, y)",
         "wrapSlot(x, 7)", "哈希表容量改为正值 y，返回 x 对 y 的非负余数，支持负 x。",
         [("-1",6),("9",2)], [("-1,3",2),("4,4",0)])
contract("kt", 11, "rating-band", "qualityStep", "levelShift", "paintLevel", "if (x >= 80) 1 else 0",
         "if (x >= y) 1 else 0", "levelShift(x, 80)", "质量分级门槛调整为 y，达到时返回 1，否则为 0。",
         [("79",0),("80",1)], [("4,4",1),("5,6",0)])
contract("java", 8, "fee-offset", "grossPrice", "addTax", "listPrice", "x + x / 10", "x + x * y / 100",
         "addTax(x, 10)", "报价方法支持传入非负整数百分比 y，非负原价 x 加上取整后的税。输入不超过 10000。",
         [("19",20),("100",110)], [("9,25",11),("100,0",100)])
contract("java", 9, "meter-span", "tripleBar", "scaleBar", "statusBar", "x * 3", "x * y",
         "scaleBar(x, 3)", "进度条缩放因子改成 y，返回 x 乘 y，输入保证积合法。",
         [("5",15),("0",0)], [("4,7",28),("5,0",0)])
contract("java", 10, "shift-distance", "hourPart", "unitPart", "timePanel", "x / 60", "x / y", "unitPart(x, 60)",
         "换算单位不再固定为每小时 60 分钟，非负数 x 整除正数 y。",
         [("121",2),("12",0)], [("10,4",2),("6,3",2)])
contract("java", 11, "capped-delta", "degreeGap", "fromTarget", "viewTemp", "Math.abs(x - 22)", "Math.abs(x - y)",
         "fromTarget(x, 22)", "温差以指定参照温度 y 计算，返回两数差的绝对值。温度都在 -100 至 100。",
         [("20",2),("22",0)], [("-3,2",5),("8,6",2)])

