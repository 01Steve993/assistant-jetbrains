"""Follow-ups after stale suggestions and changes that need an explicit user decision."""
from routing.bank import Case, repair


def followup(lang, slot, family, name, signature, old, good, wrong, request, previous, correction, probes, effects=""):
    repair(lang, slot, family, name, signature, old, good, wrong, correction, probes,
           history=[dict(prompt=request, answer=previous)], effects=effects)


followup("py", 0, "escaped-dot", "file_stem", "(name)", 'return name.split(".")[0]',
         'return name.rsplit(".", 1)[0] if "." in name[1:] else name', 'return name.rsplit(".", 1)[0]',
         "只去掉文件名的最后一个扩展名。", "可以按第一个点拆分后取前缀。",
         "按上一条需求改成处理最后一个点，开头的单个点是隐藏标志，不能当扩展分隔符。",
         [('"a.b.c"', "a.b"), ('".cache"', ".cache"), ('".a.b"', ".a"), ('"LICENSE"', "LICENSE")])
followup("py", 1, "stock-rollback", "consume", "(stock, requests)",
         "for k, n in requests:\n    stock[k] -= n\nreturn True",
         "copy = stock.copy()\nfor k, n in requests:\n    if n <= 0 or copy.get(k, 0) < n:\n        return False\n"
         "    copy[k] -= n\nstock.update(copy)\nreturn True",
         "for k, n in requests:\n    if n <= 0 or stock.get(k, 0) < n:\n        return False\n    stock[k] -= n\nreturn True",
         "按顺序扣减 (SKU, 正数量) 请求，库存键未知、数量不合法或库存不足返回 False，否则全部应用并返回 True。",
         "之前的提案逐项检查，检查一项就立刻扣减一项。",
         "失败时原字典不得发生变化，重复货号需要累计。成功才修改库存，空单成功。",
         [('{"a":5}, [("a",4),("a",2)]', False), ('{"a":1}, [("a",1)]', True), ('{}, [("X",1)]', False),
          ('{"z":1}, [("z",0)]', False), ('{}, []', True)],
         'stock = {"a":5,"b":2}\neq(@call(stock, [("a",4),("a",2)]), False)\neq(stock, {"a":5,"b":2})\n'
         'eq(@call(stock, [("a",1),("b",2),("a",3)]), True)\neq(stock, {"a":1,"b":0})')
followup("kt", 0, "resume-null", "resumeAt", "(saved: Int?, size: Int): Int",
         "= saved ?: 0", "= if (size <= 0) -1 else (saved ?: 0).coerceIn(0, size - 1)",
         "= if (size <= 0) -1 else (saved ?: 0).coerceIn(0, size)",
         "恢复列表滚动位置，保存位置缺失按第一行处理。", "位置上界可以放到 size。",
         "空列表和非法长度统一返回 -1，其他情况必须落在合法的零基下标内。",
         [("6,6", 5), ("null,4", 0), ("-1,2", 0), ("2,0", -1), ("null,-4", -1)])
followup("kt", 1, "wrap-counter", "advanceMark", "(value: Int, step: Int, capacity: Int): Int",
         "= (value + step) % capacity", "= if (capacity <= 0) -1 else Math.floorMod(value.toLong() + step, capacity.toLong()).toInt()",
         "= if (capacity <= 0) -1 else Math.floorMod(value + step, capacity)",
         "环形游标可向两侧移动，容量为正时落到合法的零基位置。", "可以用两个 Int 相加再取余。",
         "极值相加已经绕回。要支持任意两个 Int，还要处理负步长，并在容量非正时返回 -1。",
         [("Int.MAX_VALUE,1,3", 2), ("0,-1,4", 3), ("1,3,0", -1), ("2,1,-3", -1)])
followup("java", 0, "retry-budget", "maySend", "boolean(int count, int limit, boolean canceled)",
         "return count <= limit;", "return !canceled && count >= 0 && count < limit;",
         "return !canceled && count <= limit;",
         "count 是已发送次数，limit 是最多允许的发送总数，已取消时不允许发送。", "上次只校验了次数不超过上限。",
         "恰好用完额度的请求又发了一次，负计数也必须拦住。保留前面取消规则。",
         [("3,3,false", False), ("0,3,true", False), ("-1,3,false", False), ("1,2,false", True)])
followup("java", 1, "utf-tail", "lastGlyph", "String(String raw)",
         "return raw.substring(raw.length() - 1);",
         'return raw.isEmpty() ? "" : raw.substring(raw.offsetByCodePoints(raw.length(), -1));',
         'return raw.isEmpty() ? "" : raw.substring(raw.length() - 1);',
         "返回字符串的最后一个 Unicode 码点，不需要移除空白。", "直接截最后一个 char 应当够用。",
         "空串抛异常，末尾的表情也被截断了。空串应该原样返回。",
         [('""', ""), ('"tea🌿"', "🌿"), ('"r "', " "), ('"中"', "中")])

followup("py", 4, "literal-split", "split_fields", "(record)", "return record.split()",
         'return [s.strip() for s in record.split("|")]', 'return [s.strip() for s in record.split("|") if s.strip()]',
         "日志列由竖线分隔，每列去两端空白。", "我准备使用空白切分。",
         "相邻竖线和末尾分隔符不能丢列，空记录也要有一个空字段。",
         [('" a b | |d|"', ["a b", "", "d", ""]), ('""', [""]), ('" x "', ["x"])])
followup("py", 5, "latest-reading", "latest_reading", "(rows)", "return {k: v for k, t, v in rows}",
         "chosen = {}\nfor key, stamp, value in rows:\n    if key not in chosen or stamp >= chosen[key][0]:\n"
         "        chosen[key] = (stamp, value)\nreturn {key: pair[1] for key, pair in chosen.items()}",
         "chosen = {}\nfor key, stamp, value in rows:\n    if key not in chosen or stamp > chosen[key][0]:\n"
         "        chosen[key] = (stamp, value)\nreturn {key: pair[1] for key, pair in chosen.items()}",
         "输入是 (设备名, 整数时间戳, 读数) 列表。返回每台设备最新读数的字典，记录可能乱序。",
         "之前会保留第一次见到的最大时间戳。",
         "同一时刻以后出现的为准。不要误丢 None 和零读数，支持负时间戳。",
         [('[("x",-1,3),("y",4,0),("x",-1,None),("y",3,7)]', {"x": None, "y": 0}), ("[]", {})])
followup("kt", 4, "rw-roles", "roleSet", "(raw: String): String", '= raw.uppercase()',
         '= raw.split(",").map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSortedSet().joinToString("|")',
         '= raw.split(",").map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct().joinToString("|")',
         "逗号分隔的角色名去两端空白、转大写、丢空项、去重，用竖线连接。", "上次输出按原始输入顺序排列。",
         "再按规范化结果自然升序排列。", [('" z, A ,z,,,b"', "A|B|Z"), ('""', ""), ('" x, X "', "X")])
followup("kt", 5, "refund", "refundCount", "(events: List<Int>): Int", "= events.sum()",
         "= events.filter { it < 0 }.sumOf { -it.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()",
         "= events.filter { it < 0 }.sumOf { -it }.coerceAtLeast(0)",
         "流水中负数为退款，统计退款总额，正数和零不计。", "上次直接用 Int 对负数取反后求和。",
         "Int.MIN_VALUE 和累计超界时都应该封顶 Int.MAX_VALUE。",
         [("listOf(2,-4,-1)", 5), ("listOf(Int.MIN_VALUE)", 2147483647),
          ("listOf(-2147483647,-2)", 2147483647), ("emptyList()", 0)])
followup("java", 4, "status-key", "statusKey", "String(String status)",
         'return status.trim().toLowerCase();',
         'return status == null || status.isBlank() ? "unknown" : status.strip().toLowerCase(java.util.Locale.ROOT).replace(\' \', \'_\');',
         'return status == null || status.isBlank() ? "unknown" : status.strip().toLowerCase(java.util.Locale.ROOT);',
         "状态码去两端空白，按 Locale.ROOT 小写，内部每个普通空格换为下划线。", "之前的修改只调用了 trim 和小写转换。",
         "还需要照顾 null 和全空白，统一返回 unknown，不要合并内部相邻空格。",
         [("null", "unknown"), ('"  "', "unknown"), ('" A  B "', "a__b")])
followup("java", 5, "run-reset", "longestRise", "int(int[] samples)", "return samples.length;",
         "int best = 0, run = 0;\nfor (int i = 0; i < samples.length; i++) {\n"
         "    run = i > 0 && samples[i] > samples[i - 1] ? run + 1 : 1;\n    best = Math.max(best, run);\n}\nreturn best;",
         "int best = 0, run = 0;\nfor (int i = 0; i < samples.length; i++) {\n"
         "    run = i > 0 && samples[i] >= samples[i - 1] ? run + 1 : 1;\n    best = Math.max(best, run);\n}\nreturn best;",
         "找出最长严格连续递增段的元素个数，空数组为零。", "上次把持平也算成了增长。",
         "重复值必须断开，不要改动输入。边界数值也不能通过差值溢出误判。",
         [("new int[]{1,1,2,3,0}", 3), ("new int[]{Integer.MAX_VALUE,Integer.MIN_VALUE}", 1),
          ("new int[]{6}", 1), ("new int[]{}", 0)],
         "int[] values = {3,2,4}; @call(values); eq(values, new int[]{3,2,4});")


def clarify(lang, slot, family, name, signature, body, brief, ask, *topics):
    case = Case(lang, "recovery", slot, family, name)
    target, _ = case.method(name, signature, body)
    case.finish(f"{name} 的需求有变。{brief} 若现有信息不够，请只用一个问句向我确认具体选项，先别改代码。",
                current=target, answer=ask, fault="我已经按默认值修改完成。", topics=topics)


clarify("py", 2, "unit-choice", "reconnect_after", "(timeout)", "return timeout",
        "新协议写了等待 20，但没说明等待时间是秒还是毫秒。", "20 的单位是秒还是毫秒？", r"(?<!毫)秒", "毫秒")
clarify("py", 3, "delete-choice", "archive_user", "(user)", 'user["archived"] = True',
        "新后台只有一个“移除”按钮，产品尚未定义要软删除还是永久删除。", "移除账号应该软删除还是永久删除？",
        "软删除|归档|标记", "永久|物理|彻底|硬删除")
clarify("kt", 2, "round-choice", "billHours", "(minutes: Int): Int", "= minutes / 60",
        "新合同的零头规则缺失，法务在向上取整和四舍五入之间还没定。", "不足整小时按向上取整还是四舍五入？",
        "向上|进位", "四舍五入")
clarify("kt", 3, "locale-choice", "regionLanguage", "(device: String, account: String): String", "= account",
        "国际版在设备和账号的语言设置冲突时没有指定优先级。", "语言冲突时优先采用设备还是账号设置？",
        "设备|系统", "账号|账户")
clarify("java", 2, "cache-choice", "onCacheMiss", "int(int id)", "return -1;",
        "接口迁移后，未命中要么返回空对象要么抛异常，调用方没给契约。", "未命中应返回空对象还是抛异常？",
        "空对象|null|空值", "异常|抛错")
clarify("java", 3, "currency-choice", "amountValue", "int(int amount)", "return amount;",
        "外部供应商传入整数金额，文档缺少单位，系统同时支持元和分。", "金额字段表示元还是分？",
        "元", "分")

clarify("py", 6, "tie-choice", "newest_row", "(rows)", "return max(rows, key=lambda row: row[0])",
        "导出发生同一时间戳冲突，产品没规定到底保留首条还是末条。", "时间戳相同保留第一条还是最后一条？",
        "第一|首条|最早", "最后|末条|末尾")
clarify("py", 7, "origin-choice", "offset_of", "(page, size)", "return page * size",
        "客户端换了分页接口，还未提供起始页编号。", "新接口页码从 0 还是 1 开始？",
        "0|零", "1|一")
clarify("kt", 6, "week-choice", "startOfWeek", "(day: Int): Int", "= day - day % 7",
        "日历地区设置缺失，不知道新区域的每周从哪天开始。", "每周从周一开始还是从周日开始？",
        "周一|星期一", "周日|周天|星期日|星期天")
clarify("kt", 7, "conflict-choice", "resolveFile", "(name: String): String", "= name",
        "导入同名文件有覆盖和跳过两种策略，新需求未指定。", "同名文件要覆盖还是跳过？", "覆盖|替换", "跳过|保留")
clarify("java", 6, "direction-choice", "sortPrice", "int(int a, int b)", "return Integer.compare(a, b);",
        "商家默认排序改成按价格，没写排序方向。", "价格要升序还是降序？", "升序|低到高", "降序|高到低")
clarify("java", 7, "zone-choice", "dayStart", "int(int hour)", "return hour;",
        "新报表按自然日切分，项目同时有 UTC 和北京时间，需求没有选时区。", "自然日按 UTC 还是北京时间划分？",
        "UTC|协调世界时", "北京|东八区|上海|Asia/Shanghai")
