"""Synthetic, isolated package examples and reference traps. Only sources reach the project."""
from textwrap import dedent

dependencies = {"app": ["data"], "data": []}
sources = {}
cases = {}
examples = {}
checks = {}


def source(path, body):
    assert path not in sources
    sources[path] = dedent(body).strip() + "\n"
    return path


def locate(key, symbol, scenario, places, aliases=()):
    expected = [f"{file}:{row}" for file, rows in places.items() for row in rows]
    cases[key] = dict(id=key, group="retrieval", symbol=symbol, aliases=aliases,
                      prompt=scenario + " 返回声明和所有真正调用它的源码行，跳过导入、注释、字面量和相似名称。"
                             "同一行只报一次。仅输出用反引号包裹的相对路径:行号。",
                      sources=list(places), edits=[], citations=expected)


fees = source("data/charges.py", """
    def quote_freight(count):
        return count * 4
""")
boxes = source("app/parcels.py", """
    from data.charges import quote_freight

    def plan(items):
        base = quote_freight(items)
        sample = quote_freight(1)
        bulk = quote_freight(items + 1)
        spare = quote_freight(2)
        extra = quote_freight(3)
        return base, sample, bulk, spare, extra, quote_freight(4)
""")
manual = source("app/manual.py", """
    from data.charges import quote_freight

    def manual_price():
        return quote_freight(2)
""")
locate("dense-freight", "quote_freight", "核对运费函数 quote_freight 的全部使用位置。",
       {fees: [1], boxes: [4, 5, 6, 7, 8, 9], manual: [4]})

audit = source("data/audit_flags.py", '''
    """Old example:
    def audit_stamp(key):
        audit_stamp("draft")
    """
    def audit_stamp(key):
        return key.strip()
''')
events = source("app/audit_events.py", """
    from data.audit_flags import audit_stamp
    GUIDE = 'audit_stamp("old")'
    # audit_stamp("demo")
    def audit_stamp_v2(key):
        return key

    def emit(key):
        return audit_stamp(key), audit_stamp_v2(key)
""")
locate("docstring-audit", "audit_stamp", "清理旧审计 API 前，查出 audit_stamp 的实际影响范围。",
       {audit: [5], events: [8]})

jobs = source("data/Jobs.kt", """
    package data
    /* Old contract
    fun enqueueBatch(n: Int) = n
    */
    fun enqueueBatch(n: Int): Int = if (n <= 1) n else enqueueBatch(n - 1)
    fun enqueueBatchNow(n: Int) = n
""")
sync = source("app/Sync.kt", '''
    package app
    import data.enqueueBatch
    val sample = """
        enqueueBatch(5)
    """
    fun tick(n: Int) = enqueueBatch(n) + enqueueBatch(1)
    fun flush() = enqueueBatch(0)
''')
locate("recursive-queue", "enqueueBatch", "检查 enqueueBatch，注意递归、一行多处调用和旧版本说明。",
       {jobs: [5], sync: [6, 7]})

ports = source("data/Ports.java", """
    package data;
    public class Ports {
        public static int boundPort(int n) {
            return Math.max(1, n);
        }
        public static int boundPortLegacy(int n) { return n; }
    }
""")
wire = source("app/Wire.java", """
    package app;
    import static data.Ports.boundPort;
    final class Wire {
        String note = "boundPort(80)";
        int open(int v) {
            return Math.max(%s, boundPort(v));
        }
    }
""" % ("1 + " * 61 + "1"))
locate("long-port", "boundPort", "核对 Java 端口限制方法 boundPort 的引用，包含静态导入后的调用。",
       {ports: [3], wire: [6]})

mail = source("data/addresses.py", """
    def clean_address(raw):
        return raw.strip()
""")
invites = source("app/invitations.py", """
    from data.addresses import clean_address as normalize_invite

    def address(raw):
        return normalize_invite(raw)

    def batch(rows):
        return [normalize_invite(row) for row in rows]
""")
letters = source("app/news.py", """
    from data import addresses
    def target(row):
        return addresses.clean_address(row)
""")
locate("alias-address", "clean_address", "追踪 clean_address，包含通过别名和模块前缀调用的地方。",
       {mail: [1], invites: [4, 7], letters: [3]}, ["normalize_invite"])

labels = source("data/Labels.kt", """
    package data
    fun badgeText(name: String) = name.trim()
""")
cards = source("app/Cards.kt", """
    package app
    import data.badgeText as renderBadge
    fun card(name: String) = renderBadge(name)
    fun row(name: String) = renderBadge(name)
    val example = "renderBadge(name)"
""")
profile = source("app/Account.kt", """
    package app
    import data.badgeText
    fun display(key: String) = badgeText(key)
""")
locate("alias-badge", "badgeText", "Account.kt 展示账户时用的徽标文本函数在哪里定义和调用？也要追踪跨文件导入的别名。",
       {labels: [2], cards: [3, 4], profile: [3]}, ["renderBadge"])

rules = source("data/Quota.java", """
    package data;
    public final class Quota {
        static int reserveUnits(int n) {
            return Math.max(n, 0);
        }
        static int reserveUnits(int n, int cap) {
            return Math.min(reserveUnits(n), cap);
        }
        int reserveUnitsNow(int n) { return n; }
    }
""")
worker = source("data/Allocator.java", """
    package data;
    final class Allocator {
        int allocate(int n) {
            // return Quota.reserveUnits(n, 0);
            int first = Quota.reserveUnits(n);
            int second = Quota.reserveUnits(n, 9);
            return first + second;
        }
    }
""")
locate("quota-overloads", "reserveUnits", "找出 Quota.reserveUnits 的两个重载以及所有调用，包括重载间委托。",
       {rules: [3, 6, 7], worker: [5, 6]})

limits = source("data/window_policy.py", """
    def clip_window(n):
        return min(30, max(1, n))
""")
windows = source("app/window_policy.py", """
    from data.window_policy import clip_window
    def requested(size):
        return clip_window(size)
    def allowed(size):
        return clip_window(size + 1)
    def current(size):
        return clip_window(size - 1)
    def retry(size):
        return clip_window(size * 2)
    def remaining(size):
        return clip_window(30 - size)
""")
overrides = source("app/overrides.py", """
    from data.window_policy import clip_window
    def override(n):
        return clip_window(n)
""")
locate("same-basename", "clip_window", "窗口上限要调整，请从 requested 函数找到实际限制窗口大小的函数，并追踪整个工程对它的使用。",
       {limits: [1], windows: [3, 5, 7, 9, 11], overrides: [3]})


def style(key, symbol, requirement, target, peer, old, new, tests):
    assert sources[target].count(old) == 1
    examples[key] = peer
    checks[key] = dedent(tests).strip()
    cases[key] = dict(id=key, group="style", symbol=symbol,
                      prompt=f"实现 {symbol}。{requirement} 遵循同包已有实现的代码风格，只修改目标文件，保留签名，不添加测试。",
                      sources=[target], citations=[], edits=[dict(op="modify", path=target, before=old, after=new)])


def java_pair(package, name, peer, signature, example, imports=""):
    def add(cls, sig, body):
        return source(f"app/{package}/{cls}.java",
                      f"package {package};\n{imports}\npublic final class {cls} {{\n"
                      f"    public static {sig} {{\n        {body}\n    }}\n}}")
    return add(name, signature, 'throw new UnsupportedOperationException();'), add(peer, *example)


stub = "throw new UnsupportedOperationException();"
style("java-clean", "canonicalTicket",
      '去掉两端空格，空串抛出消息为 empty 的 IllegalArgumentException，其余按 Locale.ROOT 转为大写。输入非 null。',
      *java_pair("tickets", "TicketCodec", "LabelCodec", "String canonicalTicket(String raw)",
                 ("String canonicalLabel(String raw)", 'final String cleaned = raw.trim();\n'
                  '        if (cleaned.isEmpty()) {\n            throw new IllegalArgumentException("empty");\n'
                  '        }\n        return cleaned.toLowerCase(Locale.ROOT);'), "import java.util.Locale;\n"),
      stub, 'final String cleaned = raw.trim();\n        if (cleaned.isEmpty()) {\n'
            '            throw new IllegalArgumentException("empty");\n        }\n        return cleaned.toUpperCase(Locale.ROOT);',
      """
      eq(tickets.TicketCodec.canonicalTicket(" aB-12 "), "AB-12");
      try { tickets.TicketCodec.canonicalTicket("   "); throw new AssertionError(); }
      catch (IllegalArgumentException ex) { eq(ex.getMessage(), "empty"); }
      """)

style("java-format", "orderKey",
      "给非负订单号加 order: 前缀，数字至少六位，左侧补零，较长的号码保留全部数字。",
      *java_pair("keys", "OrderKeys", "CustomerKeys", "String orderKey(long id)",
                 ("String customerKey(long id)", 'return String.format(java.util.Locale.ROOT, "customer:%04d", id);')),
      stub, 'return String.format(java.util.Locale.ROOT, "order:%06d", id);',
      """
      eq(keys.OrderKeys.orderKey(42), "order:000042");
      eq(keys.OrderKeys.orderKey(12345678), "order:12345678");
      eq(keys.OrderKeys.orderKey(0), "order:000000");
      """)

style("java-time", "minutesToSeconds", "将分钟转换为秒，负数先归零，保证输入不超过一百万分钟。",
      *java_pair("clock", "RetryClock", "SessionClock", "long minutesToSeconds(long value)",
                 ("long hoursToMinutes(long value)", "final long safe = Math.max(0L, value);\n"
                  "        return java.util.concurrent.TimeUnit.HOURS.toMinutes(safe);")),
      stub, "final long safe = Math.max(0L, value);\n        return java.util.concurrent.TimeUnit.MINUTES.toSeconds(safe);",
      """
      eq(clock.RetryClock.minutesToSeconds(-1), 0L);
      eq(clock.RetryClock.minutesToSeconds(20), 1200L);
      eq(clock.RetryClock.minutesToSeconds(1000000), 60000000L);
      """)

style("py-slug", "warehouse_path", "仓库编码去掉两端空白并转小写，返回 /warehouses/ 加处理后的编码。",
      source("app/routes/warehouse_path.py", """
          def warehouse_path(code: str) -> str:
              raise NotImplementedError
      """),
      source("app/routes/customer_path.py", '''
          def customer_path(code: str) -> str:
              slug = code.strip().upper()
              return f"/customers/{slug}"
      '''),
      "raise NotImplementedError", 'slug = code.strip().lower()\n    return f"/warehouses/{slug}"',
      """
      assert warehouse_path("  NE-A ") == "/warehouses/ne-a"
      assert warehouse_path("") == "/warehouses/"
      """)

style("py-totals", "sum_by_sku", "把 (sku, count) 列表的数量按 sku 累加，负数也要计入，返回普通 dict。",
      source("app/counts/sku_totals.py", """
          def sum_by_sku(rows):
              raise NotImplementedError
      """),
      source("app/counts/region_totals.py", """
          from collections import defaultdict

          def sum_by_region(rows):
              totals = defaultdict(int)
              for region, amount in rows:
                  totals[region] += amount
              return dict(totals)
      """),
      "def sum_by_sku(rows):\n    raise NotImplementedError",
      "from collections import defaultdict\n\n\ndef sum_by_sku(rows):\n    totals = defaultdict(int)\n"
      "    for sku, count in rows:\n        totals[sku] += count\n    return dict(totals)",
      """
      out = sum_by_sku([("tea", 4), ("coffee", 1), ("tea", -2)])
      assert type(out) is dict and out == {"tea": 2, "coffee": 1}
      assert sum_by_sku([]) == {}
      """)

style("py-first", "first_active", "返回第一个 active 为真的用户字典的 name。没有匹配时返回 None，active 缺失按假处理。",
      source("app/actors/first_active.py", """
          def first_active(users):
              raise NotImplementedError
      """),
      source("app/actors/first_owner.py", """
          def first_owner(users):
              return next((u["id"] for u in users if u.get("owner")), None)
      """),
      "raise NotImplementedError", 'return next((u["name"] for u in users if u.get("active")), None)',
      """
      assert first_active([]) is None
      assert first_active([{}, {"active": False}]) is None
      assert first_active([{}, {"active": 1, "name": "B"}, {"active": True, "name": "C"}]) == "B"
      """)

style("kt-fallback", "cardTitle", '标题去掉两端空格，null 或空白时返回 "Untitled"。',
      source("app/titles/CardTitle.kt", """
          package titles
          fun cardTitle(raw: String?): String = TODO()
      """),
      source("app/titles/MenuTitle.kt", """
          package titles
          fun menuTitle(raw: String?): String =
              raw.orEmpty().trim().ifBlank { "Menu" }
      """),
      "= TODO()", '=\n    raw.orEmpty().trim().ifBlank { "Untitled" }',
      """
      check(titles.cardTitle(null) == "Untitled")
      check(titles.cardTitle("  ") == "Untitled")
      check(titles.cardTitle(" Example ") == "Example")
      """)

style("kt-pipeline", "channelCodes", "对列表中每条编码去掉两端空白，剔除空串，按首次出现顺序去重，大小写敏感。",
      source("app/lists/ChannelCodes.kt", """
          package lists
          fun channelCodes(entries: List<String>): List<String> = TODO()
      """),
      source("app/lists/MarketCodes.kt", """
          package lists
          fun marketCodes(entries: List<String>): List<String> =
              entries.asSequence()
                  .map(String::trim)
                  .filter(String::isNotEmpty)
                  .sorted()
                  .toList()
      """),
      "= TODO()", "=\n    entries.asSequence()\n        .map(String::trim)\n        .filter(String::isNotEmpty)\n"
                  "        .distinct()\n        .toList()",
      """
      check(lists.channelCodes(listOf(" b", "A ", "", "  ", "b ", "a")) == listOf("b", "A", "a"))
      check(lists.channelCodes(emptyList()).isEmpty())
      """)
