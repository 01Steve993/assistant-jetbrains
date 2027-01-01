"""Independent migrations. Hidden probes exercise both the new API and its existing consumers."""
from routing.bank import Case, assertions, modify, sources


def migrate(lang, slot, family, api, entry, operation, probes, *, old="", args="x", call="x", extra=(), goal="",
            java_return="int"):
    case = Case(lang, "refactor", slot, family, api if slot == 2 else old or entry)
    pkg = case.pkg
    data, app = "data." + pkg, "app." + pkg
    java, py = lang == "java", lang == "py"

    def owner(name):
        return name if py else name[0].upper() + name[1:]

    def target(package, stem, name):
        return f"{package}.{name}" if lang == "kt" else f"{package}.{stem}.{name}"

    def method(stem, name, parameters, expr, use=None):
        if py:
            code = f"def {name}({parameters}):\n    return {expr}"
            return code if use is None else "from " + use.rsplit(".", 1)[0] + " import " + use.split(".")[-1] + "\n\n\n" + code
        if java:
            result = java_return if name == api else "int"
            code = (f"public final class {stem} {{\n    public static {result} {name}({parameters}) {{\n"
                    f"        return {expr};\n    }}\n}}")
            return code if use is None else f"import static {use};\n\n" + code
        code = f"fun {name}({parameters}): Int = {expr}"
        return code if use is None else f"import {use}\n\n" + code

    def full(package, code):
        return ("" if py else f"package {package}" + (";\n\n" if java else "\n\n")) + code + "\n"

    def replace(path, package, text):
        return modify(path, sources[path].rstrip("\n"), full(package, text).rstrip("\n"))

    def signature(names):
        if py:
            return names
        return ", ".join(("int " + n if java else n + ": Int") for n in names.split(", "))

    edits, tests = [], []
    stem = owner(old or api)
    signature_x = signature("x")
    actual = target(data, stem, api)
    original = target(data, stem, old)
    previous = operation
    before, after = f"{old}(x)", f"{api}({call})"
    entry_args = signature_x
    if slot == 0:
        path = data.replace(".", "/") + f"/{stem}.{lang}"
        created = full(data, method(stem, api, signature_x, operation))
        edits.append(dict(op="create", path=path, after=created))
        original, before = None, operation
        prompt = f"把 {entry} 的计算提取到新文件 {path}，提供公开函数 {api}(x)，让原入口调用它。"
    elif slot == 1:
        path = case.source("data", stem, method(stem, old, signature_x, operation))
        new_stem = owner(api)
        destination = path.rsplit("/", 1)[0] + f"/{new_stem}.{lang}"
        edits += [replace(path, data, method(new_stem, api, signature_x, operation)),
                  dict(op="rename", path=path, destination=destination)]
        actual = target(data, new_stem, api)
        prompt = f"将 {old} 更名为 {api}，用 rename 把定义文件改为 {new_stem}.{lang}，同步{'公开类名和' if java else ''}所有调用方。"
    elif slot == 2:
        path = case.source("data", stem, method(stem, api, signature_x, operation))
        destination = path.rsplit("/", 1)[0] + f"/shared/{stem}.{lang}"
        if not py:
            edits.append(modify(path, f"package {data}", f"package {data}.shared"))
        edits.append(dict(op="move", path=path, destination=destination))
        before, original, actual = after, actual, target(data + ".shared", stem, api)
        prompt = f"用 move 将 {api} 的定义文件移到 {destination}，同步包路径和所有调用方，保留函数名。"
    elif slot == 3:
        path = case.source("data", stem, method(stem, old, signature_x, operation))
        edits.append(dict(op="delete", path=path))
        case.source("data", owner(api), method(owner(api), api, signature_x, operation))
        actual = target(data, owner(api), api)
        prompt = f"已有等价实现 {api}。让 {entry} 直接调用它，并用 delete 删除冗余的 {path}，不要改动现有替代实现。"
    elif slot in (4, 5):
        previous, operation = operation
        if slot == 5:
            entry_args = signature("x, y")
            before = f"{old}(x, y)"
        path = case.source("data", stem, method(stem, old, entry_args, previous))
        edits.append(replace(path, data, method(stem, api, signature(args) if slot == 4 else args, operation)))
        prompt = f"将 {old} 替换为 {api}({args})。{goal} 更新 {entry}，保持其旧行为。定义文件和类名不变，不保留旧接口。"
    elif slot == 6:
        path = case.source("data", stem, method(stem, old, signature_x, operation))
        edits.append(dict(op="delete", path=path))
        actual, after = None, operation
        prompt = f"仅有 {entry} 使用 {old}，将计算内联到调用处并用 delete 删除 {path}。"
    else:
        previous, operation = operation
        path = case.source("data", stem, method(stem, old, signature_x, previous))
        edits.append(replace(path, data, method(stem, api, signature_x, operation)))
        prompt = f"{goal} 将 {old} 替换成 {api}，更新两个调用方。保留原类名和文件名，删除旧接口。"
        after = call
    if java_return == "long":
        tests.extend(f"eq({actual}({arg}), {value}L);" for arg, value in extra)
    elif actual:
        tests.append(assertions(lang, actual, extra or probes))
    if slot in (4, 5, 7):
        # Inspect the compiled API, not comments or old names in the file path.
        if py:
            tests.append(f'eq(hasattr({data}.{stem}, "{old}"), False)')
        elif java:
            tests.append(f'eq(java.util.Arrays.stream({data}.{stem}.class.getDeclaredMethods())'
                         f'.anyMatch(m -> m.getName().equals("{old}")), false);')
        else:
            tests.append(f'eq(Class.forName("{data}.{stem}Kt").declaredMethods.any {{ it.name == "{old}" }}, false)')

    def consumer(name, before_expr, after_expr, expected):
        cls = owner(name)
        path = case.source("app", cls, method(cls, name, entry_args, before_expr, original))
        revised = method(cls, name, entry_args, after_expr, actual)
        edits.append(replace(path, app, revised))
        tests.append(assertions(lang, target(app, cls, name), expected))
        return path, replace(path, app, method(cls, name, entry_args, f"({after_expr}) + 1", actual))

    if slot == 7:
        consumer(entry + ("_next" if py else "Next"), before + " + 1", f"({after}) + 1",
                 [(x, result + 1) for x, result in probes])
    current, wrong = consumer(entry, before, after, probes)
    rules = [("caller", rf"\bcall_{api}\b" if py else rf"\b{api}\s*\(")] if actual else []
    case.finish(prompt + " 保留应用入口的签名和行为，仅修改必要源码。", current=current, edits=edits,
                bad=edits[:-1] + [wrong], tests="\n".join(tests), rules=rules)


migrate("py", 0, "parcel", "billable_units", "parcel_units", "max(1, (x + 4) // 5)",
        [("0", 1), ("9", 2), ("10", 2), ("11", 3)])
migrate("kt", 0, "tariff", "rushFee", "deliveryCharge", "if (x < 3) 8 else 0", [("0", 8), ("3", 0), ("8", 0)])
migrate("java", 0, "display-id", "maskCode", "rowIdentifier", "Math.floorMod(x, 1000)",
        [("-1", 999), ("1000", 0), ("9999", 999)])
migrate("py", 1, "rename-tax", "rounded_tax", "invoice_tax", "(x * 17 + 50) // 100",
        [("0", 0), ("100", 17), ("10", 2)], old="vat")
migrate("kt", 1, "rename-trace", "traceLevel", "logPriority", "x.coerceIn(0, 4)",
        [("-2", 0), ("3", 3), ("7", 4)], old="rawLevel")
migrate("java", 1, "rename-rank", "roundRank", "awardRank", "Math.floorDiv(x, 10) * 10",
        [("1", 0), ("-1", -10), ("42", 40)], old="snapRank")
migrate("py", 2, "move-ttl", "days_left", "remaining", "max(0, 30 - x)", [("20", 10), ("31", 0)])
migrate("kt", 2, "move-queue", "queueCount", "unreadCount", "x.countOneBits()", [("0", 0), ("5", 2), ("-1", 32)])
migrate("java", 2, "move-delta", "deltaSign", "movement", "Integer.signum(x)", [("-9", -1), ("0", 0), ("12", 1)])
migrate("py", 3, "legacy-sample", "peak_bin", "volume_bucket", "abs(x) // 5",
        [("-18", 3), ("4", 0), ("70", 14)], old="old_peak")
migrate("kt", 3, "legacy-time", "delayTicks", "scheduleTicks", "(x.coerceAtLeast(0) / 50)",
        [("-4", 0), ("149", 2), ("250", 5)], old="delayFrames")
migrate("java", 3, "legacy-vote", "voteWeight", "votingPower", "x < 5 ? 1 : x < 10 ? 2 : 4",
        [("0", 1), ("5", 2), ("10", 4)], old="oldWeight")

migrate("py", 4, "config-step", "round_to", "page_floor", ("x // 20 * 20", "x // step * step"),
        [("19", 0), ("20", 20), ("-1", -20)], old="round_page", args="x, step", call="x, 20",
        extra=[("17, 3", 15), ("-4, 5", -5), ("10, 2", 10)], goal="改为向下对齐到给定正整数步长。")
migrate("kt", 4, "config-quota", "quotaLeft", "freeCalls", ("(12 - x).coerceAtLeast(0)", "(limit - x).coerceAtLeast(0)"),
        [("5", 7), ("14", 0)], old="dailyLeft", args="x, limit", call="x, 12",
        extra=[("3, 4", 1), ("4, 3", 0)], goal="上限改成 Int 参数，按上限减已用量再归零下限。")
migrate("java", 4, "config-order", "packingCost", "shipPrice", ("x == 0 ? 0 : x + 8", "x == 0 ? 0 : x + base"),
        [("0", 0), ("2", 10)], old="packPrice", args="x, base", call="x, 8",
        extra=[("0, 5", 0), ("3, 7", 10)], goal="固定起步费改为 int 参数，零件订单仍为零。")
migrate("py", 5, "all-weights", "total_weight", "pair_weight", ("x + y", "sum(values)"),
        [("2, 7", 9), ("1, -1", 0)], old="add_weight", args="values", call="[x, y]",
        extra=[("[]", 0), ("[2,3,5]", 10)], goal="接受任意长度整数列表，空列表和为零。")
migrate("kt", 5, "all-speeds", "peakSpeed", "topSpeed", ("maxOf(x,y)", "values.maxOrNull() ?: 0"),
        [("5, 7", 7), ("-1, -2", -1)], old="faster", args="values: List<Int>", call="listOf(x, y)",
        extra=[("emptyList()", 0), ("listOf(5,8,2)", 8), ("listOf(-2)", -2)], goal="取所有值中的最大数，空列表返回零。")
migrate("java", 5, "all-flags", "combinedFlags", "pairFlags",
        ("x | y", "java.util.Arrays.stream(values).reduce(0, (a,b) -> a | b)"),
        [("1, 4", 5), ("7, 2", 7)], old="bothFlags", args="int[] values", call="new int[]{x, y}",
        extra=[("new int[]{}", 0), ("new int[]{1,4,8,1}", 13)], goal="按位或合并所有标志，空数组返回零。")
migrate("py", 6, "inline-bits", "", "packet_bytes", "(x + 7) // 8", [("0", 0), ("8", 1), ("9", 2)], old="to_bytes")
migrate("kt", 6, "inline-bounds", "", "musicVolume", "x.coerceIn(0, 100)",
        [("-1", 0), ("22", 22), ("119", 100)], old="boundVolume")
migrate("java", 6, "inline-port", "", "channelNumber", "x & 255", [("-1", 255), ("257", 1)], old="channelMask")
migrate("py", 7, "api-meters", "distance_m", "distance_text", ("x * 3", "x * 3000"), [("2", 6), ("0", 0)],
        old="distance_km", call="distance_m(x) // 1000", extra=[("3", 9000), ("0", 0)],
        goal="距离接口由公里改成米，每单位等于 3000 米，应用端仍显示公里。")
migrate("kt", 7, "api-index", "zeroIndex", "shownNumber", ("x + 1", "x"), [("5", 6), ("0", 1)],
        old="oneIndex", call="zeroIndex(x) + 1", extra=[("7", 7), ("0", 0)],
        goal="数据层改用零基下标，直接返回传入值。应用继续用一基编号。")
migrate("java", 7, "api-cents", "priceCents", "priceLabel", ("x * 7", "x * 700L"),
        [("4", 28), ("0", 0), ("4_000_000", 28_000_000), ("-4_000_000", -28_000_000)],
        old="priceDollars", call="(int) (priceCents(x) / 100L)", java_return="long",
        extra=[("5", 3500), ("0", 0), ("4_000_000", 2_800_000_000), ("Integer.MAX_VALUE", 1_503_238_552_900)],
        goal="单价七元，数据接口由元切换成分，用 long 返回精确分值。应用端仍按原 int 语义显示元。")
