"""Independent paired trial, with no policy labels in the model-facing fixture."""
from routing.bank import repair
from routing.fresh import migrate
from routing.questions import trace
from routing.recovery import clarify, followup
from routing.retrieval import locate
from routing.styles import style


trace("py", 16, "partition-code", "last_port", "(s)", 'return s.rpartition(":")[2]',
      "多段地址和没有分隔符的地址如何处理？", [('"a:b:9"', "9"), ('"node"', "node"), ('"h:"', "")])
trace("py", 17, "counter-copy", "row_balance", "(x)", "a = [x]\nb = a[:]\na += b\nreturn len(b) + sum(a)",
      "切片副本会共享底层列表吗？", [("1", 3), ("-2", -3), ("0", 1)])
trace("py", 18, "window-stop", "zigzag", "(word)", "return word[-2::-2]",
      "负步长从倒数第二个字母开始。", [('"abcdef"', "eca"), ('"a"', ""), ('"abcde"', "db")])
trace("py", 19, "freeze-default", "late_values", "(x)",
      "fs = [lambda i=i: i + x for i in (2, 5)]\nx += 3\nreturn fs[0]() * fs[1]()",
      "注意闭包与默认参数的不同。", [("0", 40), ("-1", 28), ("1", 54)])
trace("kt", 16, "redact-front", "shortHead", "(s: String): String", '= s.removePrefix("pre").takeLast(3)',
      "小写前缀删除后显示哪些字符？", [('"prefix"', "fix"), ('"pre"', ""), ('"abcx"', "bcx")])
trace("kt", 17, "lens-view", "editWindow", "(x: Int): Int",
      "{ val a = mutableListOf(0, x, 7); val view = a.subList(1,3); view[1] = x-1; return a.sum() }",
      "子视图与原列表共享元素，修改后如何求和？", [("4",7), ("0",-1), ("-3",-7)])
trace("kt", 18, "pad-mask", "edgeWrap", "(n: Int): String", '= n.toString().padStart(3, \'~\')',
      "确认填充与负号的位置。", [("-4","~-4"), ("3050","3050"), ("7","~~7")])
trace("kt", 19, "tally-pair", "pairMeter", "(x: Int): Int",
      "{ var y = x; val f = { y++ }; return f() + 2 * f() }",
      "闭包自增表达式分别返回什么值？", [("0",2), ("2",8), ("-1",-1)])
trace("java", 16, "ring-shift", "cellOf", "int(int v)", "return (v >>> 1) & 7;",
      "无符号右移的低位。", [("-1",7), ("16",0), ("27",5)])
trace("java", 17, "builder-delete", "capName", "String(String s)",
      "StringBuilder b = new StringBuilder(s); if(b.length()>1) b.delete(0,2); return b.reverse().toString();",
      "命中删除分支后再反转。", [('"moon"',"no"), ('"a"',"a"), ('"ab"',"")])
trace("java", 18, "encode-tab", "gapCount", "int(String s)", 'return s.split(",", -1).length;',
      "空片段如何计数？", [('""',1), ('",a,,"',4), ('"a,b"',2)])
trace("java", 19, "increment-gate", "gatePass", "int(int n)",
      "if (n <= 2 && ++n > 2) return 10; return n - 1;",
      "注意短路条件和进入分支之前的副作用。", [("1",1), ("2",10), ("4",3)])

locate("py", 16, "hook-alias", "job_hook", "检测导入别名与条件表达式。",
       "|def job_hook(j):\n    return str(j)",
       "from data.@pkg.Policy import job_hook as notify_job\n|token = notify_job(1) if True else 'no'",
       "from data.@pkg.Policy import job_hook\n# job_hook(2)\n|tasks = [job_hook(k) for k in range(3)]", ["notify_job"])
locate("py", 17, "queue-lazy", "pop_signal", "局部导入后在循环内调用。",
       "|def pop_signal(v):\n    return v + 3",
       "def consume(q):\n    from data.@pkg.Policy import pop_signal as take_one\n    while q:\n        |yield take_one(q.pop())",
       "from data.@pkg import Policy\n|start = Policy.pop_signal(0)", ["take_one"])
locate("py", 18, "state-cell", "load_cell", "核对静态初始化。",
       "|def load_cell(i):\n    return i * i",
       'from data.@pkg.Policy import load_cell\nclass Cells:\n    |current = load_cell(3)\n    example = "load_cell(2)"')
locate("py", 19, "time-key", "tick_key", "同一行的嵌套调用仅列一次。",
       "|def tick_key(k):\n    return k + 1",
       "from data.@pkg.Policy import tick_key\n|s = tick_key(tick_key(9))",
       "from data.@pkg.Policy import tick_key\n|by_tick = {tick_key(5): 1}")
locate("kt", 16, "pod-text", "podTag", "检查模板与普通文本。",
       "|fun podTag(n: Int) = n * 2", 'import data.@pkg.podTag\n|val title = "${podTag(3)}: podTag(9)"')
locate("kt", 17, "stream-box", "streamBox", "全限定调用与别名。",
       "|fun streamBox(n: Int) = n + 1",
       'import data.@pkg.streamBox as boxIt\n|val packs = (1..3).map { "${boxIt(it)}" }',
       "|val sentinel = data.@pkg.streamBox(-1)", ["boxIt"])
locate("kt", 18, "file-gate", "isReady", "过滤字符串与方法值。",
       "|fun isReady(n: Int) = n > 2",
       'import data.@pkg.isReady\nval gate = ::isReady\n|val result = if (isReady(5)) "ok" else "isReady(0)"')
locate("kt", 19, "ref-bag", "unitRef", "排除多行注释。",
       "|fun unitRef(x: Int) = x",
       'import data.@pkg.unitRef\n/* unitRef(9) */\n|val view = """id=${unitRef(8)}"""',
       'import data.@pkg.unitRef\n|fun cell() = listOf(1).map { unitRef(it) }')
locate("java", 16, "idx-key", "paintKey", "查静态初始化表达式。",
       "|public static int paintKey(int i) { return i*3; }",
       "import data.@pkg.Policy;\n|static int shade = Policy.paintKey(3);")
locate("java", 17, "ref-static", "useCounter", "全限定名称与静态导入。",
       "|public static int useCounter(int x) { return x+1; }",
       "import static data.@pkg.Policy.useCounter;\n|int count() { return useCounter(1); }",
       "|int start = data.@pkg.Policy.useCounter(2);")
locate("java", 18, "min-weight", "clipWeight", "过滤示例文档。",
       "|public static int clipWeight(int i) { return Math.max(1,i); }",
       'import data.@pkg.Policy;\nString sample = "Policy.clipWeight(11)";\n|int amount = Policy.clipWeight(1);')
locate("java", 19, "launch-inline", "boxHours", "处理 lambda 和内嵌调用。",
       "|public static int boxHours(int x) { return x*24; }",
       "import data.@pkg.Policy;\n|java.util.function.IntUnaryOperator f = i -> Policy.boxHours(i);",
       "import data.@pkg.Policy;\n|int cap = Math.min(Policy.boxHours(7),100);")


repair("py", 16, "credit-round", "fee_units", "(cents)", "return int(cents * 0.025)",
       "return (cents + 20) // 40", "return cents // 40",
       "非负整数分支付手续费按 1/40 计算，精确到分，半分向上取整。不能用浮点。",
       [("19",0), ("20",1), ("60",2), ("10**30+20",10**30//40+1)])
repair("py", 17, "tag-colon", "tail_note", "(s)", 'return s.split(":")[1]',
       'return s.partition(":")[2]', 'return s.rpartition(":")[2]',
       "取首个冒号后面的完整原文，没有冒号就返回空串。", [('":a:b"',"a:b"), ('"a"',""), ('"x: y"'," y")])
repair("py", 18, "clock-digits", "valid_mm", "(s)", "return int(s) < 60",
       "return len(s) == 2 and s.isascii() and s.isdigit() and int(s) < 60",
       "return len(s) == 2 and s.isdecimal() and int(s) < 60",
       "合法分钟必须恰好两位 ASCII 十进制数字，且代表 00 到 59。其余字符串返回 False。",
       [('"０４"',False), ('"09"',True), ('"59"',True), ('"60"',False), ('"-1"',False), ('""',False)])
repair("py", 19, "pass-limit", "take_pass", "(passes, k)", "return passes.pop(k)",
       "if passes.get(k, 0) <= 0: return False\npasses[k] -= 1\nreturn True",
       "passes[k] = passes.get(k, 0) - 1\nreturn passes[k] >= 0",
       "库存字典只有类型存在且库存大于零时才扣一张并返回 True，失败返回 False 且原对象不动。",
       [('{"id":2},"id"',True), ('{},"x"',False)],
       effects='p = {"x":1, "y":0}\neq(@call(p,"x"), True)\neq(@call(p,"y"), False)\neq(@call(p,"z"), False)\neq(p, {"x":0, "y":0})')
repair("kt", 16, "range-check", "withinReach", "(x: Int, y: Int, limit: Int): Boolean",
       "= kotlin.math.abs(x - y) <= limit", "= kotlin.math.abs(x.toLong() - y) <= limit",
       "= kotlin.math.abs(x - y).toLong() <= limit",
       "绝对距离不超过 limit 才返回 true，负限制不允许。防止极值差溢出。",
       [("Int.MIN_VALUE,0,1",False), ("Int.MAX_VALUE,Int.MIN_VALUE,2",False), ("4,1,3",True), ("3,3,-1",False)])
repair("kt", 17, "prefix-zero", "catalogId", "(n: Int): String", "= n.toString()",
       '= "X" + n.toString().padStart(4, \'0\')', '= "X" + n.toString().takeLast(4)',
       "非负编号前加 X，数字部分至少四位，左补零，不得丢失高位。", [('2',"X0002"), ("12345","X12345"), ("0","X0000")])
repair("kt", 18, "choice-null", "firstSet", "(arr: List<String?>): String?",
       "= arr.first()", "= arr.firstOrNull { it != null }", "= arr.firstOrNull { !it.isNullOrBlank() }",
       "返回第一个非 null 字符串，允许空串。没有则返回 null。", [('listOf(null,"","x")',""), ('emptyList()',None), ('listOf(null,"  ")',"  ")])
repair("kt", 19, "missing-ticks", "firstGap", "(marks: List<Int>): Int",
       "= marks.size", "{ val seen = marks.toSet(); var k = 0; while (k in seen) k++; return k }",
       "= marks.distinct().size", "找出第一个缺少的非负库存流水号，忽略负数，允许重复，列表无序。",
       [("listOf(-1,2,0,0)",1), ("listOf(2,1)",0), ("listOf(0,2,1)",3), ("emptyList()",0)])
repair("java", 16, "per-order", "splitCost", "int(int amount, int n)", "return amount / n;",
       "return n <= 0 ? 0 : amount / n + (amount % n == 0 ? 0 : 1);", "return n <= 0 ? 0 : (amount+n-1)/n;",
       "非负金额分 n 份，返回整分向上取整的金额，n 非正返回 0。不要溢出。",
       [("Integer.MAX_VALUE,2",1073741824), ("11,3",4), ("7,0",0), ("6,2",3)])
repair("java", 17, "tail-token", "fileEnding", "String(String n)", 'return n.substring(n.indexOf(".")+1);',
       'int i = n.lastIndexOf("."); return i < 1 ? "" : n.substring(i+1);', 'return n.substring(n.lastIndexOf(".")+1);',
       "文件名最后一个点后为扩展名。没有点、唯一的点在首位时返回空串。", [('".ignore"',""),('"noext"',""),('"t.tar.bz"', "bz")])
repair("java", 18, "pct-step", "barUnits", "int(int value, int bound)", "return value * 100 / bound;",
       "return bound <= 0 || value < 0 ? 0 : (int)Math.min(100, value * 100L / bound);",
       "return bound == 0 ? 0 : Math.min(100, value * 100 / bound);",
       "有符号 Int 进度百分比向下取整并限制到 0 至 100。bound 非正时为 0。", [("1,3",33), ("Integer.MAX_VALUE,Integer.MAX_VALUE",100), ("4,-1",0), ("123,100",100)])
repair("java", 19, "range-days", "validDates", "boolean(int year, int day)", "return day <= 365;",
       "return day >= 1 && day <= (java.time.Year.isLeap(year) ? 366 : 365);",
       "return day >= 1 && day <= (year%4 == 0 ? 366 : 365);",
       "公历一年内的日序从 1 开始，正确判断世纪闰年。",
       [("1900,366",False), ("2000,366",True), ("2028,366",True), ("2023,0",False), ("2021,365",True)])


style("py", 16, "suffix-note", "remove_log", "(name)", "只移除精确的末尾 .log，其他原样。",
      "remove_tmp", 'return name.removesuffix(".tmp")', 'return name.removesuffix(".log")',
      'return name.replace(".log", "")', [('".log.txt"',".log.txt"), ('"a.log.log"',"a.log")], "removesuffix")
style("py", 17, "skip-empty", "text_count", "(items)", "统计列表中非空字符串的数量，不忽略空格。",
      "short_count", 'return sum(1 for v in items if len(v) <= 2)', 'return sum(1 for v in items if v)',
      "return sum(1 for v in items if v.strip())", [('["a",""," "]',2), ('[]',0)], "sum GeneratorExp")
style("py", 18, "bin-run", "has_expired", "(items)", "给定剩余天数，任一个小于 0 才返回 True。",
      "has_due", "return any(n == 0 for n in items)", "return any(n < 0 for n in items)",
      "return any(n <= 0 for n in items)", [("[1,0]",False), ("[0,-2]",True), ("[]",False)], "any")
style("py", 19, "stock-labels", "stock_labels", "(labels)", "库存标签先去除两端空白，排除空标签，按首次出现去重，返回列表。",
      "channel_labels", "return list(dict.fromkeys(x for x in labels if x))",
      "return list(dict.fromkeys(v.strip() for v in labels if v.strip()))", "return list(dict.fromkeys(labels))",
      [('["z ","a","z"," "]',["z","a"]), ("[]",[])], "fromkeys")
style("kt", 16, "tab-fill", "alignUnit", "(s: String): String", "字符串长度不足 6 就在右侧补空格到 6。",
      "alignPair", "= s.padEnd(2)", "= s.padEnd(6)", "= s.padStart(6)",
      [('"yo"',"yo    "), ('"lengthy"',"lengthy")], {"padEnd":r"\bpadEnd\s*\("})
style("kt", 17, "read-sign", "hasDebit", "(values: List<Int>): Boolean", "仅当存在负数时返回 true。",
      "hasSix", "= values.any { it == 6 }", "= values.any { it < 0 }", "= values.any { it <= 0 }",
      [("listOf(3,0)",False), ("listOf(-1)",True), ("emptyList()",False)], {"any": r"\bany\s*[{(]"})
style("kt", 18, "leaf-skip", "activeFlags", "(s: String): Int", "统计字符 y 和 Y 的总数。",
      "totalStars", "= s.count { it == '*' }", "= s.count { it == 'y' || it == 'Y' }", "= s.count { it == 'y' }",
      [('"YxyY"',3), ('""',0)], {"count":r"\bcount\s*[{(]"})
style("kt", 19, "tax-band", "taxBand", "(cents: Int): Int", "支付手续费档位为 cents / 200 的整数部分，限制在 1 至 12。",
      "unitBand", "= (cents / 10).coerceIn(0, 5)", "= (cents / 200).coerceIn(1, 12)",
      "= (cents / 200).coerceIn(0,12)", [("-1",1), ("600",3), ("Int.MAX_VALUE",12)], {"coerce":r"\bcoerceIn\s*\("})
style("java", 16, "outer-strip", "trimNote", "String(String s)", "移除两端 Unicode 空白。",
      "trimLabel", "return s.strip();", "return s.strip();", "return s.trim();",
      [('"\\u2003sky\\u2003"',"sky"), ('"  z z  "',"z z")], {"strip":r"\bstrip\s*\("})
style("java", 17, "trim-heading", "trimHeader", "String(String s)", "仅移除开头空白，保留末尾。",
      "stripKey", "return s.stripLeading();", "return s.stripLeading();", "return s.strip();",
      [('"  a  "',"a  "), ('""',"")], {"stripLeading":r"\bstripLeading\s*\("})
style("java", 18, "join-bar", "joinTitle", "String(String[] words)", "用竖线分隔所有元素，空元素保留。",
      "joinPath", 'return String.join("/", words);', 'return String.join("|", words);', 'return String.join("/", words);',
      [('new String[]{"a","","x"}',"a||x"), ('new String[]{}',"")], {"join":r"String\.join\s*\("})
style("java", 19, "exact-add", "nextStock", "int(int stock, int qty)",
      "库存数量相加，正溢出饱和到 Integer.MAX_VALUE。输入都非负。使用相邻代码的精确运算方式。",
      "sumSafe", "try { return Math.addExact(stock,qty); } catch (ArithmeticException e) { return 0; }",
      "try { return Math.addExact(stock,qty); } catch (ArithmeticException e) { return Integer.MAX_VALUE; }",
      "return stock+qty;", [("Integer.MAX_VALUE,2",2147483647), ("7,3",10), ("0,0",0)], {"addExact":r"\baddExact\s*\("})

followup("py", 16, "bag-lines", "parse_ids", "(s)", 'return s.split(" ")',
         "return s.split()", 'return s.strip().split(" ")',
         "用连续空白切成 ID 数组。", "我会在空格处拆分。",
         "制表符、换行也要分隔，首尾不留空项。", [(' " A\\tB\\nC  "',["A","B","C"]), ('" "',[])])
followup("py", 17, "ledger-undo", "credit_all", "(ledger, batch)",
         "ledger.update(batch)\nreturn True",
         "if any(k not in ledger or v < 0 for k,v in batch.items()): return False\nfor k,v in batch.items(): ledger[k] += v\nreturn True",
         "for k,v in batch.items():\n    if k not in ledger or v < 0: return False\n    ledger[k] += v\nreturn True",
         "给现有账户统一加余额。", "逐项入账。",
         "要有原子性，batch 为字典，负数或账户不存在则全部回滚返回 False，成功才给已有账本累加并返回 True。",
         [('{"x":4},{"x":2}',True), ('{},{"x":1}',False)],
         effects='p={"x":3}\neq(@call(p, {"x":5,"t":8}), False)\neq(p,{"x":3})\neq(@call(p,{"x":2}),True)\neq(p,{"x":5})')
clarify("py", 18, "page-choice", "first_page", "()", "return None",
        "外部文档从 1 开始，内部文档从 0 开始，调用端没注明用哪套。", "首页用 0 还是 1？", "0|零", "1|一")
clarify("py", 19, "weight-choice", "parcel_mass", "(n)", "return n",
        "报表要求包裹质量，却没有决定显示千克还是磅。", "报表用千克还是磅？", "千克|公斤|kg", "磅|lb")
followup("kt", 16, "spacer", "oneGap", "(s: String): String", '= s.trim()',
         '= s.trim().replace(Regex(" +"), " ")', '= s.trim().replace("  ", " ")',
         "去掉首尾空格，中间连续空格留一个。", "替换一对空格。",
         "任意长度的连续 ASCII 空格都要合并，输入只含字母和空格。", [(' " a     b "',"a b"), ('"  "',"")])
followup("kt", 17, "balance-ledger", "finalBalance", "(start: Int, entries: List<Int>): Int", "= start + entries.sum()",
         "{ var left = start; for (v in entries) { if (v > left || v < 0) return start; left -= v }; return left }",
         "= start - entries.sum()", "从非负余额按顺序扣款，任一笔不合规时保留初始余额。", "按所有支出总和扣款。",
         "逐笔扣款，负支出或超过剩余余额就整笔回滚返回 start，不能先求和。",
         [("10,listOf(2,7)",1), ("7,listOf(6,2)",7), ("3,listOf(-2,1)",3), ("2,listOf(Int.MAX_VALUE,2)",2)])
clarify("kt", 18, "vat-choice", "includeVat", "(): Boolean?", "= null",
        "报价单的两版定义分别为含税和未税，未确定采用哪版。", "要用含税还是未税价格？", "含税", "未税|不含税")
clarify("kt", 19, "null-choice", "dropNulls", "(): Boolean?", "= null",
        "缺失记录是否保留尚无定论，保留方案和过滤方案都在评审。", "缺失记录保留还是过滤？", "保留", "过滤|丢弃|移除|删除")
followup("java", 16, "blank-first", "chooseTag", "String(String a, String b)", "return a;",
         "return a == null || a.isBlank() ? b : a;", "return a == null ? b : a;",
         "a 没有内容时返回备用值 b。", "只处理 null。",
         "全空白和空串也没有内容，非空串保持原样。", [('null,"X"',"X"), ('"  ","B"',"B"), ('" a ","B"'," a ")])
followup("java", 17, "double-guard", "safeDouble", "int(int n)", "return n*2;",
         "return (int)Math.max(Integer.MIN_VALUE,Math.min(Integer.MAX_VALUE, n * 2L));",
         "return n*2;", "整数翻倍要保持饱和。", "直接乘二。",
         "正负溢出都必须饱和。", [("Integer.MAX_VALUE",2147483647), ("-2000000000",-2147483648), ("2",4)])
clarify("java", 18, "timeout-choice", "expireNow", "Boolean()", "return null;",
        "零超时有两种互斥设计，立即过期或永不过期，当前没有依据选择。", "零超时表示立即过期还是永不过期？", "立即|马上", "永不|不过期|永久")
clarify("java", 19, "owner-choice", "ownerLabel", "String()", 'return "";',
        "报告署名有创建者与审批者两个候选，尚无决定。", "署名用创建者还是审批者？", "创建|作者", "审批|审核")


migrate("py", 16, "spool-block", "blocks_16", "blocks_for", "thumb_blocks", "raw_blocks",
        "(x+15)//16", "(x+y-1)//y", "(x, 16)",
        "原模块 blocks_16 下线。两个调用方 thumb_blocks 和 raw_blocks 同时改用新函数 blocks_for(x, y)，按正整数 y 分块、块数向上取整。两端继续传块大小 16。",
        [("0",0),("17",2),("80",5)], [("13,3",5),("0,1",0)])
migrate("py", 17, "daily-tier", "daily_points", "cap_points", "award_note", "",
        "min(12, x // 3)", "min(y, x // 3)", "(x, 12)",
        "在现有模块增加 cap_points(x, y) 取 x 整除 3 和上限 y 中的小者。旧接口保持并转调它，award_note 直接使用新函数，默认上限 12。",
        [("21",7),("44",12)], [("34,9",9),("27,16",9)])
migrate("py", 18, "bin-pattern", "", "mark_bin", "bulk_bin", "online_bin",
        "(x ^ 13) & 31", "(x ^ 13) & 31", "(x)",
        "将 bulk_bin 与 online_bin 共享的按位映射抽取到新文件 @path，公开 mark_bin(x)。两端通过该函数调用；保留业务额外偏移。",
        [("0",13),("31",18)], [("13",0),("36",9)])
migrate("py", 19, "dock-gap", "dock_gap", "right_gap", "ramp_gap", "yard_gap",
        "max(0, x-y)", "max(0, y-x)", "(5, x)",
        "dock_gap 的参数次序需要调整，原文件换成唯一函数 right_gap(x, y)，从 y 减 x 最低取 0。ramp_gap 与 yard_gap 相应传参。",
        [("2",0),("17",12)], [("10,2",0),("3,5",2)])
migrate("kt", 16, "wire-slots", "wireSlots", "slotAt", "homeSlot", "mapSlot",
        "(x + 2) % 11", "(x + y) % 11", "(x, 2)",
        "wireSlots 接口改为 slotAt(x,y)，同一个文件只留后者。返回两数相加后对 11 取余。homeSlot 和 mapSlot 同时改调它，原偏移 2。",
        [("0",2),("21",1)], [("9,5",3),("3,4",7)])
migrate("kt", 17, "stamp-duty", "stampDuty", "dutyFor", "stampView", "",
        "if (x >= 10) 1 else 0", "if (x >= y) 1 else 0", "(x, 10)",
        "stampDuty 的旧方法保留做包装，委托给同文件新入口 dutyFor(x, y)，x 至少为 y 返回 1，否则 0。原门槛为 10。stampView 直接调新函数。",
        [("9",0),("10",1)], [("9,8",1),("7,10",0)])
migrate("kt", 18, "mesh-parity", "", "meshParity", "cardMark", "wireMark",
        "x.countOneBits() % 2", "x.countOneBits() % 2", "(x)",
        "抽取 cardMark 和 wireMark 共有的位奇偶计算到文件 @path 中的 meshParity(x)，两处都用它，展示层加数不变。",
        [("3",0),("7",1)], [("0",0),("15",0),("32",1)])
migrate("kt", 19, "cart-columns", "columnOf", "columnFrom", "gridColumn", "headColumn",
        "(x + 1) % (y + 1)", "(y + 1) % (x + 1)", "(5, x)",
        "columnOf 的入参顺序需要互换，同文件仅保留 columnFrom(x, y)，计算 (y+1) 对 (x+1) 的余数。gridColumn、headColumn 对应调整。",
        [("4",5),("5",0)], [("4,7",3),("1,3",0)])
migrate("java", 16, "metric-rate", "readValue", "roundTo", "pageValue", "rowValue",
        "x/3*3", "x/y*y", "(x, 3)",
        "让 pageValue 与 rowValue 都改用 roundTo(x, y)，向下取为正整数 y 的倍数，沿用步长 3。原类内只留新静态方法，去掉 readValue。",
        [("8",6),("9",9)], [("22,5",20),("0,9",0)])
migrate("java", 17, "bot-tags", "taskTag", "tagAt", "jobHint", "",
        "(x & 15)", "(x & y)", "(x, 15)",
        "旧方法 taskTag 作为适配层保留，转调原类的新静态方法 tagAt(x, y)，求 x 与掩码 y 按位与。jobHint 直接用 tagAt，原掩码 15。",
        [("4",4),("33",1)], [("13,3",1),("12,7",4)])
migrate("java", 18, "median-rank", "", "middleRank", "queueRank", "setRank",
        "x/2+1", "x/2+1", "(x)",
        "queueRank 与 setRank 的共同逻辑提取到文件 @path，公开静态方法 middleRank(x)，两个入口均调用它并保留单独的加数。",
        [("2",2),("11",6)], [("0",1),("6",4)])
migrate("java", 19, "stride-mix", "rawStride", "strideAt", "textStride", "iconStride",
        "(x << 1) ^ y", "(y << 1) ^ x", "(5, x)",
        "Swap the two parameters of rawStride. Keep the class but expose only strideAt(x, y), returning (y << 1) ^ x. Adapt textStride and iconStride.",
        [("4",13),("2",1)], [("7,3",1),("0,1",2)])

