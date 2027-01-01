"""Sealed edit-only tasks. Eligibility depends on runtime errors, never the hidden oracle."""
from routing.bank import repair
from routing.fresh import migrate


def extract(lang, family, name, a, b, expression, intent, expected, english=False):
    if english:
        text = f"Extract the shared {intent} calculation in {a} and {b} into a new file @path as {name}(x)."
    else:
        text = f"抽取 {a} 和 {b} 中各自重复的{intent}计算到新文件 @path，提供 {name}(x)。"
    migrate(lang, 22, family, "", name, a, b, expression, expression, "(x)",
            text + " 两处直接调用它，应用层各自的附加值留在原处。",
            expected[:3], expected[3:])


extract("kt", "sample-bin", "sampleTail", "screenSampleTick", "exportSampleTick",
        "x % 11 * 3", "采样周期剩余位置的三倍", [("2",6),("11",0),("34",3),("10",30),("100",3)])
extract("kt", "compass", "turnQuarter", "drawNeedleStep", "measureNeedleStep",
        "(x + 45) / 90", "nearest quarter turn (degrees)", [("0",0),("44",0),("45",1),("90",1),("100",1)], True)
extract("kt", "pitch-slot", "pitchScore", "renderPitchLabel", "serializePitchLabel",
        "x / 12 + x % 12 * 2", "八度号加半音偏移两倍的分值", [("0",0),("11",22),("26",6),("49",6),("100",16)])
extract("kt", "roll-ends", "rollWaste", "paperLeftStrip", "paperRightStrip",
        "(17 - x % 17) % 17", "纸卷补齐下一整段需增加的长度", [("0",0),("34",0),("35",16),("67",1),("100",2)])
extract("java", "tone-cell", "toneCell", "waveLabel", "toneLabel",
        "Integer.highestOneBit(x)", "最高有效位权重", [("0",0),("12",8),("64",64),("100",64),("19",16)])
extract("java", "wrist-band", "bandGroup", "guestColour", "vendorColour",
        "(x / 8 + 2) % 5", "每八人一组的轮换色号", [("0",2),("8",3),("24",0),("39",1),("100",4)])
extract("java", "seat-path", "rowDepth", "outerSeatDepth", "innerSeatDepth",
        "Math.min(x, 100 - x)", "distance to the closest exit", [("1",1),("50",50),("81",19),("0",0),("100",0)], True)
extract("java", "rack-cell", "rackAxis", "topHandle", "sideHandle",
        "(x % 6) * 10 + x / 6", "格号映射到排号列号的编码", [("5",50),("6",1),("17",52),("42",7),("100",56)])
extract("py", "grade-cluster", "badge_cluster", "quick_badge", "saved_badge",
        "sum(map(int, str(x)))", "编号各位数字之和", [("0",0),("32",5),("100",1),("9",9),("99",18)])
extract("py", "cable-ring", "ring_bound", "plug_front", "plug_back",
        "x.bit_length()", "表示端口编号所需位数", [("0",0),("8",4),("33",6),("3",2),("100",7)])
extract("py", "ferry-tide", "tide_phase", "pier_badge", "boat_badge",
        "abs(x % 18 - 9)", "潮汐相位到中点的距离", [("0",9),("9",0),("18",9),("23",4),("100",1)])
extract("py", "mosaic", "mosaic_index", "canvas_tile", "brush_tile",
        "(x * x + 3) % 13", "cyclic tile index", [("0",3),("2",7),("12",4),("20",0),("100",6)], True)


def swap(lang, family, old, new, a, b, expr, calls, probes):
    reverse = expr.translate(str.maketrans("xy", "yx"))
    migrate(lang, 23, family, old, new, a, b, expr, reverse, "(5, x)",
            f"对调 {old} 的两个形参，原文件内改名为 {new}(x, y)，公式变为 {reverse}。"
            f"去掉原名字。{a}、{b} 调新函数时第一个参数固定传 5，文件与类名都不变。",
            calls, probes)


swap("kt", "panel-id", "tileKey", "panelKey", "drawGrid", "saveGrid", "x * 1000 + y",
     [("0",5),("13",13005)], [("7,2",2007),("10,90",90010)])
swap("kt", "lens-scale", "calcZoom", "zoomMark", "wideMark", "zoomPreview", "(x + 1) * (y + 2)",
     [("1",14),("9",70)], [("0,4",10),("4,3",24)])
swap("kt", "trim-wheel", "rollStart", "startMark", "timeRest", "phaseRest", "(x + 101 - y) % 101",
     [("0",96),("10",5)], [("9,2",94),("3,80",77)])
swap("kt", "hinge", "oldBend", "bendAxis", "hingeTop", "hingeBottom", "x * x - y",
     [("2",-1),("10",95)], [("2,7",47),("9,4",7)])
swap("java", "margin-tag", "tagLine", "lineTag", "listTag", "printTag", "(x + y) * x",
     [("3",24),("0",0)], [("4,3",21),("5,2",14)])
swap("java", "fold-edge", "foldUnit", "edgeFold", "pageFold", "coverFold", "(x * 7 + y * 3) % 23",
     [("1",22),("2",6)], [("2,4",11),("1,6",22)])
swap("java", "rack-depth", "rackDepth", "depthOf", "rackBook", "rackBox", "x / (y + 1)",
     [("11",1),("12",2)], [("3,24",6),("6,29",4)])
swap("java", "water-spot", "dropRank", "rankDrop", "dropTop", "dropFloor", "(x + 1) % (y + 2)",
     [("6",0),("14",1)], [("3,10",1),("7,39",4)])
swap("py", "ship-unit", "render_bin", "bin_label", "bin_csv", "bin_pdf", "x // (y + 2) + y",
     [("1",5),("21",8)], [("3,10",5),("7,3",7)])
swap("py", "flow-vane", "fan_tick", "vane_tick", "fan_knob", "fan_label", "(x ^ y) + x",
     [("5",5),("9",21)], [("6,12",22),("3,8",19)])
swap("py", "crate-due", "crate_tier", "crate_fee", "crate_table", "crate_note", "x * y - 3 * x",
     [("1",2),("8",16)], [("2,3",-3),("9,7",42)])
swap("py", "signal-edge", "signal_band", "band_tick", "signal_loss", "signal_rate", "(x + 2 * y) // 4",
     [("1",2),("14",6)], [("2,24",7),("8,1",4)])


def replace(lang, family, old, new, a, b, base, expr, constant, calls, probes):
    migrate(lang, 20, family, old, new, a, b, base, expr, f"(x, {constant})",
            f"修改 {old} 的公开接口。保留原路径和类名，用 {new}(x, y) 取代原函数，计算 {expr}，调用时 y 为正整数。"
            f"不保留旧入口。调整调用方 {a} 与 {b}，传入原有默认值 y={constant}。",
            calls, probes)


replace("kt", "salvage", "oldSalvage", "salvageAt", "readScrap", "sendScrap",
        "x - x / 8", "x - x / y", 8, [("7",7),("17",15)], [("42,3",28),("9,2",5)])
replace("kt", "tier-start", "floorStart", "tierStart", "dialFloor", "baseFloor",
        "x - x % 6", "x - x % y", 6, [("8",6),("30",30)], [("37,5",35),("72,8",72)])
replace("kt", "headroom", "headLimit", "roomTo", "barRoom", "pinRoom",
        "(42 - x).coerceAtLeast(0)", "(y - x).coerceAtLeast(0)", 42,
        [("3",39),("50",0)], [("60,70",10),("9,7",0)])
replace("kt", "fold-bit", "edgeBits", "countEdge", "foldCard", "foldText",
        "(x and 31).countOneBits()", "(x and y).countOneBits()", 31,
        [("34",1),("15",4)], [("5,7",2),("33,1",1)])
replace("java", "bezel", "bezelArea", "frameArea", "dialSize", "faceSize",
        "x * x - 9", "x * x - y * y", 3, [("1",-8),("5",16)], [("8,4",48),("3,9",-72)])
replace("java", "slope", "slopeBase", "slopeAt", "rampShort", "rampLong",
        "x * 5 / 3", "x * y / 3", 5, [("1",1),("12",20)], [("3,4",4),("7,2",4)])
replace("java", "balance-key", "keyCount", "keyBias", "readBias", "writeBias",
        "Math.abs(23 - x)", "Math.abs(y - x)", 23, [("25",2),("19",4)], [("17,7",10),("3,11",8)])
replace("java", "pulse-mask", "pulseTick", "bitIndex", "lowPulse", "highPulse",
        "Integer.bitCount(x ^ 12)", "Integer.bitCount(x ^ y)", 12,
        [("12",0),("3",4)], [("10,8",1),("6,9",4)])
replace("py", "layover", "wait_cost", "wait_units", "bus_stop", "rail_stop",
        "(x // 5) ** 2", "(x // y) ** 2", 5, [("4",0),("18",9)], [("13,3",16),("7,6",1)])
replace("py", "queue-offset", "queue_badge", "queue_pos", "list_badge", "tile_badge",
        "x % 9 + 1", "x % y + 1", 9, [("0",1),("17",9)], [("14,4",3),("22,7",2)])
replace("py", "glass-limit", "paint_layers", "layer_pairs", "rim_count", "base_count",
        "min(x, 10) * 2", "min(x, y) * 2", 10, [("3",6),("14",20)], [("8,6",12),("6,30",12)])
replace("py", "tally-line", "mark_digits", "count_marks", "daily_marks", "weekly_marks",
        "str(x).count('1')", "str(x).count(str(y))", 1,
        [("11",2),("45",0)], [("44,4",2),("100,0",2)])


def wrap(lang, family, old, new, client, base, expr, constant, calls, probes):
    migrate(lang, 21, family, old, new, client, "", base, expr, f"(x, {constant})",
            f"在 {old} 同文件加入 {new}(x, y) 计算 {expr}。旧方法保留，改为委托给新函数，默认 y={constant}。"
            f"{client} 跳过包装层，直接使用新函数和该默认值。", calls, probes)


wrap("kt", "climb", "fixedRise", "riseFrom", "riseArrow", "2 * x + 3 * 4", "2 * x + 3 * y", 4,
     [("3",18),("11",34)], [("10,1",23),("0,9",27)])
wrap("kt", "depth-cap", "depthBand", "depthCapped", "viewDepth", "minOf(8, x % 10)", "minOf(y, x % 10)", 8,
     [("19",8),("20",0)], [("25,3",3),("91,8",1)])
wrap("kt", "trip-rate", "tripTotal", "tripFactor", "tripBoard", "x + (x / 4) * 3", "x + (x / 4) * y", 3,
     [("5",8),("12",21)], [("11,7",25),("3,9",3)])
wrap("kt", "post-zone", "lineZone", "zoneEntry", "zoneTitle", "if (x % 3 == 0) 8 else x", "if (x % 3 == 0) y else x", 8,
     [("6",8),("7",7)], [("12,4",4),("2,13",2)])
wrap("java", "fare-step", "oldStep", "stepAt", "displayStep", "x < 6 ? 0 : 1 + x - 6", "x < y ? 0 : 1 + x - y", 6,
     [("5",0),("8",3)], [("4,4",1),("3,5",0)])
wrap("java", "rep-color", "repTone", "toneOf", "nameTone", "x % 4 == 1 ? 3 : 0", "x % 4 == 1 ? y : 0", 3,
     [("5",3),("4",0)], [("9,6",6),("11,4",0)])
wrap("java", "delta-badge", "badgeBase", "badgeAt", "badgeHint", "(x + 7) * (x - 7)", "(x + y) * (x - y)", 7,
     [("6",-13),("9",32)], [("4,3",7),("1,7",-48)])
wrap("java", "scale-pad", "padded", "padBy", "printScale", "x + Math.max(2, x / 4)", "x + Math.max(y, x / 4)", 2,
     [("3",5),("17",21)], [("16,7",23),("30,1",37)])
wrap("py", "loop-carry", "carry_loop", "count_carry", "carry_head", "(x * 7) // 10", "(x * y) // 10", 7,
     [("1",0),("9",6)], [("30,9",27),("10,0",0)])
wrap("py", "paddle", "paddle_tail", "tail_for", "paddle_key", "max(4, x) - min(4, x)", "max(y, x) - min(y, x)", 4,
     [("2",2),("8",4)], [("3,12",9),("13,6",7)])
wrap("py", "scent", "scent_strength", "scent_at", "scent_stamp", "(x + 5) ** 2", "(x + y) ** 2", 5,
     [("0",25),("2",49)], [("8,2",100),("3,4",49)])
wrap("py", "drum-score", "drum_score", "score_drum", "drum_tab", "(x // 2) % 6", "(x // 2) % y", 6,
     [("11",5),("13",0)], [("8,3",1),("15,4",3)])


repair("py", 20, "refund-cut", "refund_net", "(total, bp)", "return int(total * (1 - bp / 10000))",
       "return total * (10000 - bp) // 10000", "return total - total * bp // 10000",
       "非负金额退款，手续费为 bp 个基点（0..10000），剩余金额向下取整。大整数也要精确。",
       [("1,100",0),("199,5000",99),("10**40+1,0",10**40+1)])
repair("py", 20, "session-end", "session_valid", "(when, expires)", "return when <= expires",
       "return expires is not None and when < expires", "return expires is None or when < expires",
       "登录令牌只有过期时间已知且当前整数时间严格早于它才有效，None 代表未知。",
       [("5,5",False),("0,None",False),("0,1",True)])
repair("py", 20, "stock-lock", "enough_parts", "(parts, need)", "return len(parts) >= len(need)",
       "return all(v > 0 and parts.get(k, 0) >= v for k, v in need.items()) and bool(need)",
       "return all(parts.get(k, 0) >= v for k, v in need.items())",
       "库存核对，需求字典非空且各数量为正且每项均有足够库存才通过。没有的物料库存为 0。",
       [('{"a":2},{"a":2}',True), ('{},{}',False), ('{"a":1},{"a":0}',False), ('{},{"b":1}',False)])
repair("py", 20, "token-match", "scope_all", "(scopes, needed)", "return needed in scopes",
       "return bool(needed) and set(needed) <= set(scopes)", "return any(k in scopes for k in needed)",
       "权限列表校验，需求列表中每个完整字符串都已授权且需求非空时才返回布尔真。重复项不影响结果。",
       [('["plan"], ["plan","save"]',False), ('["ab"], ["a"]',False), ('["view"], ["view","view"]',True), ('[],[]',False)])
repair("py", 20, "payout", "split_payment", "(cents, n)", "return [cents / n] * n",
       "q, r = divmod(cents, n)\nreturn [q + (i < r) for i in range(n)]", "return [cents // n] * n",
       "非负整数金额均分给 n 个收款人，n 正数，余下的分优先按顺序分给前面的人，每人最多多 1 分。返回整数列表。",
       [("2,3",[1,1,0]),("10,4",[3,3,2,2]),("0,1",[0])])
repair("py", 20, "expire-rows", "drop_expired", "(times, now)", "return [v for v in times if v]",
       "return [v for v in times if v is None or v > now]", "return [v for v in times if v is None or v >= now]",
       "删除到期时间不晚于 now 的记录，None 表示长期有效。保序返回新列表。",
       [("[None,1,5,6,6,2],5",[None,6,6]),("[],0",[])])
repair("py", 20, "commit-seq", "commit_ready", "(versions, seen)", "return max(versions) > seen",
       "return bool(versions) and all(v == seen + i for i,v in enumerate(versions,1))",
       "return bool(versions) and versions[-1] == seen + len(versions)",
       "并发版本核对，列表非空且从 seen+1 开始逐项连续加一才允许提交，返回布尔值。",
       [("[],1",False),("[2,3],1",True),("[1,3],1",False),("[5,5],4",False)])
repair("py", 20, "retry-seconds", "wait_seconds", "(k,)", "return 2**k", "return 1 << min(6,max(k,0))",
       "return 1 << min(5,max(k,0))", "防止位移溢出。整数 k 限制在 0 到 6 后，返回 2 的该次方，包含超大 k。",
       [("-2",1),("3",8),("10**7",64)])
repair("kt", 20, "retry-hour", "delayMinutes", "(h: Int, m: Int): Long", "= (60 * h + m).toLong()",
       "= 60L * h + m", "= (h * 60).toLong() + m", "按小时和分钟算总分钟，可为负数，避免转换前溢出。",
       [], effects="eq(@call(Int.MAX_VALUE,1),128849018821L)\neq(@call(-1,30),-30L)\neq(@call(0,6),6L)")
repair("kt", 20, "quartet", "fourSlots", "(n: Int): Int", "= (n + 3) / 4",
       "= if (n < 1) 0 else 1 + (n-1)/4", "= if (n < 1) 0 else (n+3)/4",
       "按每组四个向上取整，非正数返回零，防止 Int 溢出。",
       [("0",0),("Int.MAX_VALUE",536870912),("-1",0),("4",1),("5",2)])
repair("kt", 20, "lane-mode", "mayChangeLane", "(lanes: Int, slot: Int): Boolean", "= slot < lanes",
       "= slot >= 0 && slot < lanes && slot % 2 == 0", "= slot < lanes && slot % 2 == 0",
       "权限只覆盖非负偶数编号且严格小于 lanes 的通道。负数包括负偶数都不能授权。",
       [("5,4",True),("2,2",False),("5,-2",False),("5,3",False)])
repair("kt", 20, "fixed-debit", "canDebit", "(balance: Int, amount: Int, reserve: Int): Boolean", "= balance >= amount",
       "= amount > 0 && amount.toLong() + reserve <= balance", "= amount > 0 && amount + reserve <= balance",
       "扣款金额必须为正，且扣后余额不少于 reserve，余额与 reserve 都是非负整数，防止溢出。",
       [("5,0,0",False),("8,6,2",True),("9,Int.MAX_VALUE,2",False)])
repair("kt", 20, "week-index", "weekNumber", "(offset: Int): Int", "= offset % 7",
       "= Math.floorMod(offset, 7)", "= kotlin.math.abs(offset) % 7",
       "日期偏移投影到 0 至 6，负偏移按 7 回绕。处理 Int 最小值。",
       [("-2",5),("7",0),("Int.MIN_VALUE",5),("9",2)])
repair("kt", 20, "receipt", "paidUnits", "(packs: Int, bonus: Int): Long", "= (packs * 24 + bonus).toLong()",
       "= packs * 24L + bonus", "= 24L * packs", "支付购买的包数每包折 24 单位，另加赠品，避免整数溢出。",
       [], effects="eq(@call(0,5),5L)\neq(@call(Int.MAX_VALUE,24),51539607552L)\neq(@call(2,1),49L)")
repair("kt", 20, "gate-empty", "unlockGate", "(mask: Int, need: Int): Boolean", "= (mask and need) != 0",
       "= need != 0 && (mask and need) == need", "= (mask and need) == need",
       "授权位图检查，need 不为零并且 mask 覆盖它的全部位才可进入，包括符号位。",
       [("7,0",False),("1,3",False),("3,3",True),("-1,Int.MIN_VALUE",True)])
repair("kt", 20, "policy-lock", "mayPost", "(role: String?, frozen: Boolean): Boolean", '= role != null',
       '= !frozen && (role == "owner" || role == "writer")', '= role == "owner" || role == "writer" && !frozen',
       "发布权限只给未冻结的 owner 和 writer，区分大小写，null 无权限。",
       [('null,false',False),('"owner",true',False),('"writer",false',True),('"Owner",false',False)])
repair("java", 20, "line-span", "lineSpan", "long(int start, int end)", "return end-start+1;",
       "return Math.max(0L, (long) end - start + 1);", "return Math.max(0, end-start+1);",
       "闭区间包含的整数个数，逆序为 0，不发生 int 溢出。",
       [], effects="eq(@call(Integer.MIN_VALUE,Integer.MAX_VALUE),4294967296L); eq(@call(5,5),1L); eq(@call(3,2),0L);")
repair("java", 20, "mean-time", "minuteMid", "int(int a, int b)", "return (a+b)/2;",
       "return (int)Math.floorDiv((long)a+b, 2);", "return (int)(((long)a+b)/2);",
       "两个分钟时间戳的中点向下取整，含负数和极端值，避免溢出。",
       [("-2,-1",-2),("Integer.MAX_VALUE,Integer.MAX_VALUE",2147483647),("1,2",1)])
repair("java", 20, "bundle", "bundleCount", "int(int n, int size)", "return (n+size-1)/size;",
       "return size<=0 || n<=0 ? 0 : 1 + (n-1)/size;", "return size<=0 || n<=0 ? 0 : (n+size-1)/size;",
       "库存 n 按正数 size 打包向上取整，任一非正数返回 0，防止 int 溢出。",
       [("Integer.MAX_VALUE,2",1073741824),("1,0",0),("-1,3",0),("9,3",3)])
repair("java", 20, "coupon-use", "couponCut", "int(int total, int percent)", "return total*percent/100;",
       "return (int)((long)total * Math.min(100, Math.max(0,percent)) / 100);",
       "return total * Math.min(100, Math.max(0,percent)) / 100;",
       "支付优惠的百分数限制在 0 到 100，非负 total 乘该百分数后向下取整，避免溢出。",
       [("Integer.MAX_VALUE,200",2147483647),("300,-1",0),("7,50",3)])
repair("java", 20, "switch-flag", "gateFlag", "boolean(int flags, int bit)", "return (flags & (1 << bit)) != 0;",
       "return bit>=0 && bit<32 && (flags & (1<<bit))!=0;", "return bit>=0 && (flags & (1<<bit))!=0;",
       "授权位下标必须在 0..31 才能测试对应位，越界一律 false。", [("1,32",False),("-1,-1",False),("Integer.MIN_VALUE,31",True)])
repair("java", 20, "cost-bracket", "costBand", "long(int quantity)", "return quantity * 7;",
       "return quantity<0 ? 0L : Math.min(quantity,10)*7L + Math.max(0L,quantity-10L)*4;",
       "return quantity<0 ? 0L : Math.min(quantity,10)*7 + Math.max(0,quantity-10)*4;",
       "金额阶梯计费，非正数免费，前十件每件 7，其余每件 4。防止溢出。",
       [], effects="eq(@call(Integer.MAX_VALUE),8589934618L); eq(@call(-2),0L); eq(@call(12),78L); eq(@call(4),28L);")
repair("java", 20, "counter-back", "nextSequence", "int(int current)", "return current + 1;",
       "return current == Integer.MAX_VALUE ? 1 : current + 1;", "return current == Integer.MAX_VALUE ? 0 : current + 1;",
       "正整数序号到最大值后回绕到 1，其他正数加一。", [("1",2),("Integer.MAX_VALUE",1)])
repair("java", 20, "char-label", "firstGlyph", "String(String s)", "return s.substring(0,1);",
       'return s.isEmpty() ? "" : s.substring(0,s.offsetByCodePoints(0,1));', 'return s.isEmpty() ? "" : s.substring(0,1);',
       "返回非空字符串的第一个 Unicode 码点，代理对不要切断，空串原样返回。输入非 null。",
       [('""',""),('"abc"',"a"),('"🌲🌳"',"🌲")])
