"""Cross-module call graphs. The | marks are removed before the code enters the fixture."""
from routing.bank import Case


def locate(lang, slot, family, name, prompt, definition, client, other="", aliases=()):
    case = Case(lang, "retrieval", slot, family, name)
    refs = []
    for module, stem, content in (("data", "Policy", definition), ("app", "Client", client), ("app", "Worker", other)):
        if not content:
            continue
        code = content.replace("@pkg", case.pkg)
        if lang == "java":
            imports, body = "", code
            if code.startswith("import "):
                imports, body = code.split("\n", 1)
                imports += "\n\n"
            code = imports + f"public final class {stem} {{\n" + "\n".join("    " + line for line in body.splitlines()) + "\n}"
        path = case.source(module, stem, code.replace("|", ""))
        start = 1 if lang == "py" else 3
        refs.extend(f"{path}:{n}" for n, line in enumerate(code.splitlines(), start) if "|" in line)
    case.finish(f"{prompt} 查出 {name} 的声明和所有实际调用行，含别名调用，跳过导入、注释、字面量及非调用引用。"
                "同一行只报一次。仅输出反引号包裹的相对路径:行号。", citations=refs, aliases=aliases,
                answer=" ".join(f"`{r}`" for r in refs), fault=" ".join(f"`{r}`" for r in refs[:-1]))


locate("py", 0, "alias-ledger", "posting_id", "追踪入账编号的生成位置。",
       '|def posting_id(row):\n    return "P" + str(row)',
       'from data.@pkg.Policy import posting_id as post\nexample = "post(99)"\ndef apply(rows):\n    |return [post(x) for x in rows]',
       'from data.@pkg import Policy\ndef save(row):\n    |return Policy.posting_id(row)', aliases=["post"])
locate("py", 1, "recursive-sum", "tree_size", "目录索引改造前估计递归影响范围。",
       '|def tree_size(node):\n    |return 1 + sum(tree_size(child) for child in node)',
       'from data.@pkg.Policy import tree_size\n# tree_size([])\nvisit = tree_size\ndef render(a, b):\n'
       '    |return tree_size(a) + tree_size(b)',
       'from data.@pkg.Policy import tree_size as total_nodes\ndef list_counts(trees):\n    |return [total_nodes(x) for x in trees]',
       aliases=["total_nodes"])
locate("py", 2, "guide-entry", "sku_tag", "跳过教程里展示的方法签名。",
       '"""\ndef sku_tag(s): ...\n"""\n|def sku_tag(s):\n    return s.upper()',
       'from data.@pkg.Policy import sku_tag\ndef sku_tag_preview(s):\n    |return sku_tag(s.strip())')
locate("py", 3, "default-call", "default_region", "检查模块初始化和默认值求值的代码。",
       '|def default_region():\n    return "EU"',
       'from data.@pkg.Policy import default_region\n|DEFAULT = default_region()\n|def open_tab(region=default_region()):\n    return region',
       'from data.@pkg.Policy import default_region\nfactory = default_region\n|backup = lambda: default_region()')
locate("py", 4, "prefix-edge", "wrap_code", "追踪嵌套的编码包装。",
       '|def wrap_code(s):\n    return "[" + s + "]"\ndef unwrap_code(s):\n    return s[1:-1]',
       'import data.@pkg.Policy as pkg\n# pkg.wrap_code("old")\ndef render(s):\n    |return pkg.wrap_code(pkg.wrap_code(s))')
locate("py", 5, "deferred", "read_band", "引擎的分支中既有方法引用也有调用，留意局部导入。",
       '|def read_band(n):\n    return n % 10',
       'def choose(x):\n    from data.@pkg.Policy import read_band as band_for\n    |return band_for(x) if x else band_for(1)',
       'from data.@pkg.Policy import read_band\nhandlers = {"band": read_band}\ndef use(rows):\n'
       '    |return sum(read_band(n) for n in rows if n)', aliases=["band_for"])
locate("py", 6, "frozen-record", "location_key", "核对记录类属性的缓存。",
       '|def location_key(x):\n    return str(x)',
       'from data.@pkg.Policy import location_key\nclass Depot:\n    preview = "location_key(0)"\n    |active = location_key(1)')
locate("py", 7, "dispatch-table", "can_emit", "不要把注册回调算成执行。",
       '|def can_emit(flag):\n    return not flag',
       'from data.@pkg.Policy import can_emit\nRULES = [can_emit]\ndef dispatch(flag):\n'
       '    |if can_emit(flag):\n        return 1\n    return 0',
       'from data.@pkg.Policy import can_emit\n|can_show = can_emit(False)')

locate("kt", 0, "invoice-alias", "netAmount", "查出净额规则跨文件使用的位置。",
       '|fun netAmount(cents: Int) = cents - 1',
       'import data.@pkg.netAmount as payable\nval hint = "payable(4)"\n|fun due(x: Int) = payable(x)',
       'import data.@pkg.netAmount\n|val floor = netAmount(0)', aliases=["payable"])
locate("kt", 1, "overload-chain", "cycleCost", "两种计价重载都在本次核查范围，包含委托。",
       '|fun cycleCost(n: Int) = n * 2\n|fun cycleCost(n: Int, tax: Int) =\n    |cycleCost(n) + tax',
       'import data.@pkg.cycleCost\n// cycleCost(1)\n|fun sum(n: Int) = cycleCost(n) + cycleCost(n, 1)',
       'import data.@pkg.cycleCost as chargeCycle\n|fun seed() = chargeCycle(4, 0)', aliases=["chargeCycle"])
locate("kt", 2, "verb-noise", "activeTint", "区分同名开头的主题函数。",
       '|fun activeTint(code: String) = code.trim()\nfun activeTintV2(code: String) = code.uppercase()',
       'import data.@pkg.activeTint\n/* activeTint("red") */\n|val color = activeTint("red")')
locate("kt", 3, "recursive-log", "depthLimit", "检查回溯层级中的直接递归。",
       '|fun depthLimit(n: Int): Int {\n    |return if (n <= 1) n else depthLimit(n / 2) + 1\n}',
       'import data.@pkg.depthLimit\nval old = """\ndepthLimit(9)\n"""\n|val depth = depthLimit(100)')
locate("kt", 4, "ext-method", "toBucket", "找出扩展方法用在可空接收者上的地方。",
       '|fun String.toBucket() = this.take(1)',
       'import data.@pkg.toBucket\n|fun bucket(s: String?) = s?.toBucket()\nval format = String::toBucket')
locate("kt", 5, "init-hooks", "loadIndex", "初始化、延时加载和函数体里的索引访问都要核查。",
       '|fun loadIndex(i: Int) = i + 1',
       'import data.@pkg.loadIndex\n|val initial = loadIndex(0)\n|val next by lazy { loadIndex(initial) }\nval action = ::loadIndex',
       'import data.@pkg.loadIndex as indexAt\nclass Refresh {\n    |val markers = (1..5).map { indexAt(it) }\n}',
       aliases=["indexAt"])
locate("kt", 6, "local-variable", "hasAccess", "查权限判定逻辑的落点。",
       '|fun hasAccess(level: Int) = level >= 2',
       'import data.@pkg.hasAccess\nfun permit(level: Int): Boolean {\n    |val ok = hasAccess(level)\n    return ok\n}')
locate("kt", 7, "package-call", "countPages", "核对全限定名以及默认参数。",
       '|fun countPages(n: Int) = (n + 4) / 5',
       '|fun render(n: Int = data.@pkg.countPages(20)) = n',
       'import data.@pkg.countPages\nval example = "countPages(x)"\n|fun compact(n: Int) = countPages(n.coerceAtMost(100))')

locate("java", 0, "static-import", "lineTotal", "查找商品行合计的依赖。",
       '|public static int lineTotal(int qty) { return qty * 3; }',
       'import static data.@pkg.Policy.lineTotal;\nString tip = "lineTotal(9)";\n|int due(int q) { return lineTotal(q); }',
       'import data.@pkg.Policy;\n|int tax(int q) { return Policy.lineTotal(q) / 10; }')
locate("java", 1, "delegate", "maxItems", "核对限额重载和方法间委托。",
       '|public static int maxItems(int n) { return Math.max(1, n); }\n'
       '|public static int maxItems(int n, int cap) {\n    |return Math.min(maxItems(n), cap);\n}',
       'import data.@pkg.Policy;\n// Policy.maxItems(0)\n|int batch() { return Policy.maxItems(4, 8) + Policy.maxItems(2); }',
       'import static data.@pkg.Policy.maxItems;\n|int seed = maxItems(5);')
locate("java", 2, "sample-note", "normalizePost", "区分邮编清洗和旧示例。",
       '/* static String normalizePost(String p) { ... } */\n|public static String normalizePost(String p) { return p.strip(); }',
       'import data.@pkg.Policy;\n|String destination(String p) { return Policy.normalizePost(p); }')
locate("java", 3, "stream-call", "digestId", "核对流式任务的编号落点。",
       '|public static int digestId(int id) { return id % 50; }',
       'import data.@pkg.Policy;\njava.util.function.IntUnaryOperator fn = Policy::digestId;\n'
       'int sum(int[] ids) {\n    |return java.util.Arrays.stream(ids).map(i -> Policy.digestId(i)).sum();\n}')
locate("java", 4, "instance", "stockLevel", "检查实例方法和链式构造。",
       '|public int stockLevel(int n) { return Math.max(0, n); }',
       'import data.@pkg.Policy;\nprivate final Policy stock = new Policy();\n|int row(int x) { return stock.stockLevel(x); }',
       'import data.@pkg.Policy;\n|int value = new Policy().stockLevel(-1);')
locate("java", 5, "condition", "isVisible", "确认控制流里的可见性检查，注意全限定调用和同一行双调用。",
       '|public static boolean isVisible(int id) { return id > 0; }\npublic static boolean isVisibleHint() { return false; }',
       'import static data.@pkg.Policy.*;\nboolean show(int x) {\n    |if (!isVisible(x)) return false;\n'
       '    |return isVisible(x + 1) && isVisible(x + 2);\n}',
       '|boolean fallback = data.@pkg.Policy.isVisible(0);')
locate("java", 6, "nested-return", "encodeRow", "排查导出时的多层包装。",
       '|public static String encodeRow(String text) { return text.trim(); }',
       'import data.@pkg.Policy;\nString hint = "Policy.encodeRow(text)";\n'
       '|String escape(String x) { return Policy.encodeRow(Policy.encodeRow(x)); }')
locate("java", 7, "record-init", "zoneCode", "检查记录构造器里的区域转换。",
       '|public static int zoneCode(String zone) { return zone.length(); }',
       'import data.@pkg.Policy;\nrecord Area(int code) {\n    |Area(String zone) { this(Policy.zoneCode(zone)); }\n}',
       'import data.@pkg.Policy;\n|int defaultCode = Policy.zoneCode("base");')
