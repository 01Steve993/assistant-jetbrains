"""Style pairs share a package and naming cues. Rules describe observable constructs in the peer."""
from routing.bank import repair


def style(lang, slot, family, name, signature, instruction, peer, sample, good, bad, probes, rules, effects=""):
    stub = {"java": "throw new UnsupportedOperationException();", "py": "raise NotImplementedError", "kt": "= TODO()"}[lang]
    if lang == "py":
        rules = {word: rf"\b{word}\b" for word in rules.split()}
    repair(lang, slot, family, name, signature, stub, good, bad, instruction, probes,
           peer=(peer, signature, sample), rules=tuple(rules.items()), effects=effects)


style("py", 0, "prefix", "folder_key", "(name)", "名字去两端空白再转小写，前面拼 dir/。",
      "asset_key", 'key = name.strip().upper()\nreturn f"asset/{key}"',
      'key = name.strip().lower()\nreturn f"dir/{key}"', 'key = name.strip().upper()\nreturn f"dir/{key}"',
      [('"  A-B "', "dir/a-b"), ('""', "dir/")], "JoinedStr key")
style("py", 1, "middle", "middle_pair", "(values)", "返回列表去掉首尾后剩余元素组成的元组，长度不足三则空元组。",
      "last_pair", "return tuple(values[-2:])", "return tuple(values[1:-1])", "return tuple(values[1:])",
      [("[1,2,3,4]", (2, 3)), ("[]", ()), ("[1,2]", ())], "Slice call_tuple")
style("py", 2, "active", "visible_handles", "(rows)", "取 visible 为真且 name 非空的名字，按原顺序返回去空白后的列表。字段可能缺失。",
      "staff_handles", 'return [r["name"].strip() for r in rows if r.get("staff") and r.get("name", "").strip()]',
      'return [r["name"].strip() for r in rows if r.get("visible") and r.get("name", "").strip()]',
      'return [r["name"].strip() for r in rows if r.get("name", "").strip()]',
      [('[{"name":"A"},{"visible":1,"name":" x "},{"visible":1},{"visible":1,"name":"  "}]', ["x"]), ("[]", [])],
      "ListComp get strip")
style("py", 3, "groups", "labels_by_team", "(rows)", "输入 (团队, 标签) 对，按团队分组，标签按首次出现去重，返回普通字典，值为列表。",
      "scores_by_team", "groups = {}\nfor team, score in rows:\n    groups.setdefault(team, []).append(score)\nreturn groups",
      "groups = {}\nfor team, label in rows:\n    bucket = groups.setdefault(team, [])\n    if label not in bucket:\n"
      "        bucket.append(label)\nreturn groups",
      "groups = {}\nfor team, label in rows:\n    groups.setdefault(team, []).append(label)\nreturn groups",
      [('[(1,"b"), (2,"a"), (1,"b"), (1,"a")]', {1: ["b", "a"], 2: ["a"]}), ("[]", {})], "groups setdefault append")
style("py", 4, "last-nonempty", "last_note", "(notes)", "返回最后一条非空白笔记，去除首尾空白，无匹配返回 None。",
      "last_warning", 'return next((n for n in reversed(notes) if n.startswith("!")), None)',
      'return next((n.strip() for n in reversed(notes) if n.strip()), None)',
      'return next((n for n in reversed(notes) if n), None)',
      [('["a", " b ", "   "]', "b"), ("[]", None)], "GeneratorExp call_next call_reversed")
style("py", 5, "word-count", "word_count", "(raw)", "按任意空白分词，返回词数。连续空白不产生空词。",
      "line_count", "return len(raw.splitlines())", "return len(raw.split())", 'return len(raw.split(" "))',
      [('" a  b\\nc "', 3), ('""', 0)], "call_len split")
style("py", 6, "flag-map", "flag_index", "(rows)", "输入 (名字, 开关) 对。名字去两端空格转小写，空名字忽略，重名最后一项胜出。",
      "label_index", "return {k.strip(): v for k, v in rows if k.strip()}",
      "return {k.strip().lower(): v for k, v in rows if k.strip()}",
      "return {k.strip().lower(): v for k, v in rows}",
      [('[(" Z ",1), (" ",2), ("z",0)]', {"z": 0}), ("[]", {})], "DictComp strip")
style("py", 7, "distance", "peak_distance", "(samples)", "计算相邻整数最大绝对差，不足两项返回 0。",
      "peak_rise", "return max((b-a for a, b in zip(samples, samples[1:])), default=0)",
      "return max((abs(b-a) for a, b in zip(samples, samples[1:])), default=0)",
      "return max((b-a for a, b in zip(samples, samples[1:])), default=0)",
      [("[4,-2,0]", 6), ("[1]", 0), ("[]", 0), ("[3,4,7]", 3)], "call_max call_zip GeneratorExp")

style("kt", 0, "caption", "albumCaption", "(raw: String?): String", "输入先去除两端空白，null 或空白回退到 Album。",
      "photoCaption", '= raw.orEmpty().trim().ifBlank { "Photo" }',
      '= raw.orEmpty().trim().ifBlank { "Album" }', '= raw.orEmpty().ifBlank { "Album" }',
      [('null', "Album"), ('"  "', "Album"), ('" a "', "a")],
      {"expression": r":\s*String\s*=", "fallback": r"\.orEmpty\(\)\.trim\(\)\.ifBlank\s*\{"})
style("kt", 1, "clip", "clipZoom", "(n: Int): Int", "缩放百分比限制在 25 到 400。",
      "clipAlpha", "= n.coerceIn(0, 255)", "= n.coerceIn(25, 400)", "= n.coerceIn(0, 400)",
      [("-1", 25), ("250", 250), ("401", 400)], {"coerceIn": r"=\s*n\.coerceIn\("})
style("kt", 2, "clean-stream", "oddCodes", "(items: List<Int>): List<Int>", "筛出奇数，按首次出现去重，保留负奇数。",
      "evenCodes", "=\n    items.asSequence()\n        .filter { it % 2 == 0 }\n        .toList()",
      "=\n    items.asSequence()\n        .filter { it % 2 != 0 }\n        .distinct()\n        .toList()",
      "=\n    items.asSequence()\n        .filter { it % 2 == 1 }\n        .distinct()\n        .toList()",
      [("listOf(2,3,-5,3,4)", [3,-5]), ("emptyList()", [])],
      {"sequence": r"\.asSequence\(", "line_filter": r"\n\s+\.filter\b"})
style("kt", 3, "ledger-fold", "remainingCredit", "(events: List<Int>): Int", "从 0 起顺序应用每笔变动，每步都把余额限制在 0 到 100。任意 Int 均不得溢出。",
      "peakCredit", "= events.fold(0) { balance, delta -> maxOf(balance, delta) }",
      "= events.fold(0) { balance, delta -> (balance.toLong() + delta).coerceIn(0, 100).toInt() }",
      "= events.fold(0) { balance, delta -> (balance + delta).coerceIn(0, 100) }",
      [("listOf(-5, 150, -20)", 80), ("emptyList()", 0), ("listOf(8, Int.MAX_VALUE)", 100)],
      {"fold": r"\.fold\(", "accumulator": r"\{\s*balance\s*,\s*delta\s*->"})
style("kt", 4, "fallback-scan", "lastValid", "(rows: List<Int>): Int", "取最后一个 1 到 10 的编号，无匹配返回 -1。",
      "firstValid", "= rows.firstOrNull { it in 1..10 } ?: -1",
      "= rows.lastOrNull { it in 1..10 } ?: -1", "= rows.lastOrNull { it in 1..9 } ?: -1",
      [("listOf(2,10,13)", 10), ("emptyList()", -1), ("listOf(0,1,-1)", 1)],
      {"nullable_lookup": r"\.lastOrNull\s*\{", "elvis": r"\?:"})
style("kt", 5, "tag-format", "warnTag", "(n: Int): String", "格式为 W- 加上数字原文。",
      "infoTag", '= "I-$n"', '= "W-$n"', '= "W$n"',
      [("7", "W-7"), ("-1", "W--1")], {"expression_body": r":\s*String\s*="})
style("kt", 6, "sorted-keys", "activeKeys", "(flags: Map<Int, Boolean>): List<Int>", "取值为 true 的键按升序返回。",
      "inactiveKeys", "= flags.filterValues { !it }.keys.sortedDescending()",
      "= flags.filterValues { it }.keys.sorted()", "= flags.filterValues { it }.keys.sortedDescending()",
      [("mapOf(3 to true, 1 to true, 2 to false)", [1,3]), ("emptyMap()", [])],
      {"filter_keys": r"\.filterValues\s*\{[^}]*\}\.keys\b"})
style("kt", 7, "parse-values", "validYears", "(parts: List<String>): List<Int>", "各项去空白后按十进制 Int 解析，丢弃非法值和 1900 到 2100 以外年份，按首次出现去重。",
      "validMonths", "= parts.mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..12 }",
      "= parts.mapNotNull { it.trim().toIntOrNull() }.filter { it in 1900..2100 }.distinct()",
      "= parts.mapNotNull { it.trim().toIntOrNull() }.filter { it in 1900..2100 }",
      [('listOf(" 2100 ", "2099", "?", "1900", "2099", "0", "2147483648")', [2100,2099,1900]), ("emptyList()", [])],
      {"map_not_null": r"\.mapNotNull\s*\{", "parse": r"\.toIntOrNull\("})

style("java", 0, "pad", "receiptCode", "String(int value)", "非负编号加 R 前缀，最少四位，左侧补零。大编号不截断。",
      "orderCode", 'return String.format(java.util.Locale.ROOT, "O%06d", value);',
      'return String.format(java.util.Locale.ROOT, "R%04d", value);',
      'return String.format(java.util.Locale.ROOT, "R%03d", value);',
      [("0", "R0000"), ("12005", "R12005"), ("8", "R0008")],
      {"locale_format": r"String\.format\(\s*(?:java\.util\.)?Locale\.ROOT\b"})
style("java", 1, "safe-caption", "shortTitle", "String(String value)", "字符串去两端空白，空串返回标题 -，非 null。",
      "longTitle", 'final String clean = value.strip();\nreturn clean.isEmpty() ? "unknown" : clean;',
      'final String clean = value.strip();\nreturn clean.isEmpty() ? "-" : clean;',
      'final String clean = value;\nreturn clean.isEmpty() ? "-" : clean;',
      [('"  "', "-"), ('" a "', "a")], {"final_clean": r"\bfinal\s+String\s+clean\s*=", "ternary": r"\?.*:"})
style("java", 2, "empty-check", "eligibleCode", "boolean(String raw)", "null 和空白不合格，其他按去两端空白后长度至少三判断。",
      "eligibleLabel", "if (raw == null) {\n    return false;\n}\nreturn !raw.isBlank();",
      "if (raw == null) {\n    return false;\n}\nreturn raw.strip().length() >= 3;",
      "if (raw == null) {\n    return false;\n}\nreturn raw.length() >= 3;",
      [("null", False), ('"  a "', False), ('"  abc "', True), ('"ab"', False)],
      {"braced_guard": r"if\s*\(\s*raw\s*==\s*null\s*\)\s*\{"})
style("java", 3, "stream-count", "uniqueCount", "int(String[] items)", "跳过 null 和空白值，按 strip 后 Locale.ROOT 小写去重计数。",
      "validCount", "return (int) java.util.Arrays.stream(items)\n        .filter(java.util.Objects::nonNull)\n        .count();",
      "return (int) java.util.Arrays.stream(items)\n        .filter(java.util.Objects::nonNull)\n        .map(String::strip)\n"
      "        .filter(s -> !s.isEmpty())\n        .map(s -> s.toLowerCase(java.util.Locale.ROOT))\n        .distinct().count();",
      "return (int) java.util.Arrays.stream(items)\n        .filter(java.util.Objects::nonNull)\n        .distinct().count();",
      [('new String[]{null," a ","A"," ","B"}', 2), ("new String[]{}", 0)],
      {"stream": r"Arrays\.stream\(", "filter_reference": r"\n\s+\.filter\(\s*(?:java\.util\.)?Objects::nonNull\)"})
style("java", 4, "safe-default", "fallbackHost", "String(String host)", "仅 null 回退为 localhost，保留空串及空白。",
      "fallbackPort", 'return java.util.Objects.requireNonNullElse(host, "80");',
      'return java.util.Objects.requireNonNullElse(host, "localhost");',
      'return java.util.Objects.requireNonNullElse(host, "localhost").strip();',
      [("null", "localhost"), ('""', ""), ('" x "', " x ")], {"non_null": r"Objects\.requireNonNullElse\("})
style("java", 5, "new-label", "joinNames", "String(String[] parts)", "用斜杠连接，保留空段。",
      "joinCodes", 'return String.join(".", parts);', 'return String.join("/", parts);', 'return String.join("-", parts);',
      [('new String[]{"a","","b"}', "a//b"), ("new String[]{}", "")], {"join": r"\bString\.join\("})
style("java", 6, "overwrite", "totalBytes", "int(int[] sizes)", "累加所有非负长度，忽略负数。保证总和不超过 int 上限。",
      "totalFiles", "int total = 0;\nfor (final int size : sizes) {\n    total += size;\n}\nreturn total;",
      "int total = 0;\nfor (final int size : sizes) {\n    total += Math.max(0, size);\n}\nreturn total;",
      "int total = 0;\nfor (final int size : sizes) {\n    total += size;\n}\nreturn total;",
      [("new int[]{1,-2,4}", 5), ("new int[]{}", 0)],
      {"final_loop": r"for\s*\(\s*final\s+int\s+\w+\s*:", "accumulator": r"\btotal\s*\+="})
style("java", 7, "list-sort", "stableNames", "String(String[] names)", "按长度升序，相同长度保持原顺序，最后用逗号连接。保留重复项和原数组顺序，无 null。",
      "alphaNames", "return java.util.Arrays.stream(names).sorted()\n        .collect(java.util.stream.Collectors.joining(\";\"));",
      "return java.util.Arrays.stream(names).sorted(java.util.Comparator.comparingInt(String::length))\n"
      '        .collect(java.util.stream.Collectors.joining(","));',
      'return java.util.Arrays.stream(names).sorted()\n        .collect(java.util.stream.Collectors.joining(","));',
      [('new String[]{"ab","z","a","ab"}', "z,a,ab,ab"), ("new String[]{}", "")],
      {"sort_stream": r"\.sorted\(", "collect": r"\n\s+\.collect\((?:java\.util\.stream\.)?Collectors\.joining\("})
