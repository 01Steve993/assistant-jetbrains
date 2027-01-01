"""Boundary regressions. Each bad patch is executable but wrong on at least one hidden input."""
from routing.bank import repair

repair("py", 0, "reservation", "can_allocate", "(stock, items)",
       "return all(stock.get(k, 0) >= n for k, n in items)",
       "left = stock.copy()\nfor k, n in items:\n    if n <= 0 or left.get(k, 0) < n:\n        return False\n"
       "    left[k] -= n\nreturn True",
       "return all(0 < n <= stock.get(k, 0) for k, n in items)",
       "库存预检要累计同一货号的多条需求。未知货号、非正数量或库存不足都返回 False，空单通过，不能改原库存。",
       [('{"x": 4}, [("x", 1), ("x", 4)]', False), ('{"x": 5}, [("x", 2), ("x", 3)]', True),
        ('{}, []', True), ('{"a": 1}, [("a", 0)]', False), ('{}, [("u", 2)]', False)],
       effects='stock = {"a":3}\n@call(stock, [("a",2)])\neq(stock, {"a":3})')
repair("py", 1, "chunks", "chunk_count", "(size, capacity)", "return size // capacity",
       "return (size + capacity - 1) // capacity", "return size // capacity + 1",
       "非负整数长度按正整数容量分片，残片算一片，空文件零片。",
       [("0, 3", 0), ("8, 4", 2), ("9, 4", 3), ("10**24 + 1, 10**24", 2)])
repair("py", 2, "unescape", "untag", "(raw)", 'return raw.lstrip("log:")',
       'return raw.removeprefix("log:")', 'return raw.replace("log:", "")',
       "只剥离一次开头的 log:，保留正文中的同名片段和未标记行。",
       [('"log:logo"', "logo"), ('"log:log:x"', "log:x"), ('"a log:b"', "a log:b"), ('""', "")])
repair("py", 3, "spans", "covered_seconds", "(intervals)", "return sum(b-a for a, b in intervals)",
       "end = None\ntotal = 0\nfor a, b in sorted(intervals):\n    if a >= b:\n        continue\n"
       "    total += b - a if end is None else max(0, b - max(end, a))\n"
       "    end = b if end is None else max(end, b)\nreturn total",
       "return sum(max(0, b-a) for a, b in intervals)",
       "将无序的半开时间区间合并后计算并集长度，忽略倒置和空区间，支持负时间。保留输入顺序。",
       [("[(8, 10), (1, 9), (2, 4), (10, 12)]", 11), ("[(-8,-6),(-7,-1),(1,0)]", 7),
        ("[]", 0), ("[(0,0),(1,3),(5,6)]", 3)],
       effects="spans = [(8, 11), (2, 9), (5, 6)]\neq(@call(spans), 9)\neq(spans, [(8, 11), (2, 9), (5, 6)])")
repair("py", 4, "headers", "header_value", "(rows, key)", "return dict(rows).get(key)",
       "for name, value in reversed(rows):\n    if name.casefold() == key.casefold():\n        return value\nreturn None",
       "return next((v for k, v in rows if k.casefold() == key.casefold()), None)",
       "按 Unicode casefold 匹配请求头，重复时最后一条胜出，保留空值，没命中返回 None。",
       [('[("X", "a"), ("x", "")], "X"', ""), ('[("Straße", "v")], "STRASSE"', "v"), ('[], "a"', None)])
repair("py", 5, "percentage", "progress_pct", "(done, total)", "return done * 100 // total",
       "return max(0, min(100, done * 100 // total)) if total > 0 else 0",
       "return done * 100 // total if total > 0 else 0",
       "总量非正返回 0，否则返回向下取整并限制在 0 到 100 的整数百分比。",
       [("8,0", 0), ("-1,3", 0), ("2,3", 66), ("9,5", 100), ("3,-2", 0)])
repair("py", 6, "first-change", "first_mismatch", "(a, b)",
       "return next((i for i in range(len(a)) if a[i] != b[i]), -1)",
       "for i, (x, y) in enumerate(zip(a, b)):\n    if x != y:\n        return i\n"
       "return min(len(a), len(b)) if len(a) != len(b) else -1",
       "return next((i for i, (x, y) in enumerate(zip(a, b)) if x != y), -1)",
       "返回两个列表的首个不同下标。前缀相同而长度不同，返回短列表长度，完全相等返回 -1。",
       [("[1],[1,2]", 1), ("[1,2],[]", 0), ("[],[]", -1), ("[3,4],[3,5]", 1)])
repair("py", 7, "leaderboard", "podium", "(scores, n)", "return sorted(scores)[:n]",
       "return sorted(scores, key=lambda k: (-scores[k], k))[:max(n, 0)]",
       "return sorted(scores, key=scores.get, reverse=True)[:max(n, 0)]",
       "名字到分数的字典按分数降序，平分时名字升序。只返回前 n 个名字，非正 n 返回空列表。",
       [('{"z":9,"a":9,"b":10}, 2', ["b", "a"]), ('{"q":3}, -1', []), ('{"x":-1,"y":1}, 20', ["y", "x"])])

repair("kt", 0, "backoff", "backoffMs", "(base: Int, retries: Int): Int",
       "= base shl retries", "= (base.coerceAtLeast(0).toLong() shl retries.coerceIn(0, 31)).coerceAtMost(60000L).toInt()",
       "= (base shl retries.coerceAtLeast(0)).coerceIn(0, 60000)",
       "初始毫秒数和重试次数先各自归零下限，每重试一次翻倍，最高 60000。任意 Int 参数都不能溢出或绕回。",
       [("100, 3", 800), ("1, 32", 60000), ("Int.MAX_VALUE, 2", 60000), ("-8, 2", 0),
        ("9, -1", 9), ("0, Int.MAX_VALUE", 0)])
repair("kt", 1, "cutoff", "isPublished", "(now: Int, start: Int, end: Int): Boolean",
       "= now in start..end", "= now >= start && now < end", "= now > start && now < end",
       "展示时间左闭右开，倒置或空窗口永远不可见。",
       [("5,5,9", True), ("9,5,9", False), ("7,7,7", False), ("6,10,4", False)])
repair("kt", 2, "segments", "composePath", "(base: String, child: String): String",
       '= "$base/$child"', """= base.trimEnd('/') + "/" + child.trimStart('/')""",
       """= (base + "/" + child).replace("//", "/")""",
       "连接处只保留一条斜杠，协议头和两侧内部斜杠保持原样。",
       [('"https://a///","//b/c"', "https://a/b/c"), ('"/a//b","c"', "/a//b/c"), ('"",""', "/")])
repair("kt", 3, "unicode", "previewText", "(text: String, count: Int): String",
       "= text.take(count)", "= text.substring(0, text.offsetByCodePoints(0, count.coerceIn(0, text.codePointCount(0, text.length))))",
       "= text.take(count.coerceAtLeast(0))",
       "按 Unicode 码点取前 count 个字符，不能切断代理对，非正取空，过大取原串。",
       [('"🌿a",1', "🌿"), ('"a🌿b",2', "a🌿"), ('"abc",-1', ""), ('"字",8', "字")])
repair("kt", 4, "merge-feed", "mergeIds", "(old: List<Int>, fresh: List<Int>, limit: Int): List<Int>",
       "= (old + fresh).take(limit)", "= (fresh + old).distinct().take(limit.coerceAtLeast(0))",
       "= (fresh + old).take(limit.coerceAtLeast(0)).distinct()",
       "优先新列表再接旧列表，按首次出现去重后截到 limit，非正上限返回空列表。",
       [("listOf(2,1), listOf(3,3,2), 3", [3, 2, 1]), ("listOf(1), emptyList(), -2", []),
        ("listOf(3,4), listOf(4,1), 2", [4, 1])])
repair("kt", 5, "pickup-code", "validPickupCode", "(code: String): Boolean",
       "= code.length == 6", "= code.length == 6 && code.all { it in '0'..'9' }",
       "= code.length == 6 && code.all(Char::isDigit)",
       "取件码只能包含六位 ASCII 数字，允许前导零，不能忽略空白。",
       [('"001204"', True), ('"１２３４５６"', False), ('" 12345"', False), ('"201L48"', False),
        ('"1234567"', False), ('""', False)])
repair("kt", 6, "depth", "maxNesting", "(formula: String): Int",
       "= formula.count { it == '(' }",
       "{\n    var depth = 0\n    var peak = 0\n    for (c in formula) {\n        when (c) {\n"
       "            '(' -> peak = maxOf(peak, ++depth)\n            ')' -> if (--depth < 0) return -1\n"
       "        }\n    }\n    return if (depth == 0) peak else -1\n}",
       "= if (formula.count { it == '(' } == formula.count { it == ')' }) formula.count { it == '(' } else -1",
       "只看公式里的圆括号，返回最大嵌套层数。括号顺序错误或不成对返回 -1，无括号返回 0。",
       [('"a*(b+c)+(d)"', 1), ('"((x)+(y*(z)))"', 3), ('")("', -1), ('"(()"', -1), ('"plain"', 0), ('""', 0)])
repair("kt", 7, "round-minutes", "elapsedMinutes", "(start: Int, end: Int): Int",
       "= (end - start) / 60", "= ((end.toLong() - start).coerceAtLeast(0) + 59).div(60).toInt()",
       "= ((end - start).coerceAtLeast(0) + 59) / 60",
       "时间戳单位为秒，正时长换算分钟并向上取整，其他情况归零。支持两个 Int 时间戳极值。",
       [("60,61", 1), ("20,80", 1), ("9,-1", 0), ("Int.MIN_VALUE,Int.MAX_VALUE", 71582789)])

repair("java", 0, "clamp-add", "addQuota", "int(int left, int delta)", "return left + delta;",
       "return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, (long) left + delta));",
       "return Math.max(0, left + delta);",
       "先按精确整数求和，再饱和到 0 至 Integer.MAX_VALUE，两个参数都允许负数。",
       [("Integer.MAX_VALUE,1", 2147483647), ("Integer.MIN_VALUE,-2", 0), ("-4,9", 5), ("30,-90", 0)])
repair("java", 1, "last-seat", "seatAllowed", "boolean(int n, int capacity)",
       "return n < capacity;", "return n > 0 && n <= capacity;", "return n <= capacity;",
       "座位从 1 开始编号，最后一位也可选。", [("0,5", False), ("5,5", True), ("1,0", False), ("3,2", False)])
repair("java", 2, "tag-trim", "parseTag", "String(String line)",
       'return line.split(":")[1];', 'int p = line.indexOf(\':\');\nreturn p < 0 ? "" : line.substring(p + 1).strip();',
       'return line.substring(line.lastIndexOf(\':\') + 1).strip();',
       "取首个冒号后全部文本并去两端空白。无冒号和空值都得到空串。",
       [('"x:  a:b "', "a:b"), ('"x:"', ""), ('"raw"', ""), ('": ok"', "ok")])
repair("java", 3, "leap-day", "inMonth", "boolean(int year, int month, int day)",
       "return day >= 1 && day <= 31;",
       "return month >= 1 && month <= 12 && day >= 1 && day <= java.time.YearMonth.of(year, month).lengthOfMonth();",
       "return month >= 1 && month <= 12 && day >= 1 && day <= (month == 2 ? (year % 4 == 0 ? 29 : 28) : 31);",
       "校验公历日期，年份保证在 1 到 9999。非法月份和日期一律返回 false。注意世纪闰年和大小月。",
       [("1900,2,29", False), ("2000,2,29", True), ("2024,4,31", False), ("2020,13,2", False), ("2022,1,0", False)])
repair("java", 4, "safe-midpoint", "bucketMid", "int(int a, int b)",
       "return (a + b) / 2;", "return (int) Math.floorDiv((long) a + b, 2L);", "return (int) (((long) a + b) / 2L);",
       "返回两个任意 int 的数学平均值，向负无穷取整，不能溢出。",
       [("Integer.MIN_VALUE,Integer.MAX_VALUE", -1), ("Integer.MAX_VALUE,Integer.MAX_VALUE", 2147483647),
        ("-3,-2", -3), ("6,10", 8)])
repair("java", 5, "root-case", "matchesCode", "boolean(String a, String b)",
       "return a.equals(b);", "return a != null && b != null && a.strip().equalsIgnoreCase(b.strip());",
       "return a != null && b != null && a.equalsIgnoreCase(b);",
       "任一 null 返回 false，否则忽略两端空白和大小写比较。",
       [('null,null', False), ('" AP ","ap"', True), ('" ab","a b"', False), ('""," "', True)])
repair("java", 6, "ordinal", "nthIndex", "int(String text, char c, int n)",
       "return text.indexOf(c);",
       "if (n < 1) return -1;\nint pos = -1;\nwhile (n-- > 0) {\n    pos = text.indexOf(c, pos + 1);\n"
       "    if (pos < 0) return -1;\n}\nreturn pos;", "return n > 0 ? text.lastIndexOf(c) : -1;",
       "返回字符第 n 次出现的零基下标，次数从 1 开始。无匹配、次数不够或 n 非正返回 -1。",
       [('"aaba",\'a\',2', 1), ('"a",\'a\',3', -1), ('"a",\'a\',0', -1), ('"",\'x\',1', -1)])
repair("java", 7, "run-length", "longestRun", "int(int[] values)",
       "return values.length;",
       "int best = 0, run = 0;\nfor (int i = 0; i < values.length; i++) {\n"
       "    run = i > 0 && values[i] == values[i-1] ? run + 1 : 1;\n    best = Math.max(best, run);\n}\nreturn best;",
       "return (int) java.util.Arrays.stream(values).distinct().count();",
       "找出连续相同读数的最长长度，不能排序，空数组返回零。",
       [("new int[]{2,2,4,2,2,2}", 3), ("new int[]{}", 0), ("new int[]{1,2,1}", 1), ("new int[]{7,7,7,7}", 4)])
