"""Independent Java changes. Reference edits drive offline replay only, never live scoring."""
from pathlib import Path

fixtures = Path(__file__).parent / "engineering"
dependencies = {"billing": [], "events": [], "shipping": [], "stock": [], "queue": ["events"],
                "ops": ["billing", "stock"], "orders": ["shipping", "stock"], "web": ["billing", "shipping", "events"]}
sources = {p.relative_to(fixtures).as_posix(): p.read_text(encoding="utf-8")
           for p in sorted(fixtures.glob("*/*.java")) if p.resolve() == p.absolute()}
cases = {}
checks = {}


def add(key, group, symbol, prompt, tests, *changes):
    paths = [path for path, _, _ in changes]
    assert key not in cases and len(set(paths)) == len(paths)
    edits = []
    for path, before, after in changes:
        assert sources[path].count(before) == 1, (key, path)
        edits.append(dict(op="modify", path=path, before=before, after=after))
    cases[key] = dict(id=key, group=group, symbol=symbol, prompt=prompt + " 只修改相关现有 Java 源文件，不添加测试。",
                      sources=paths, edits=edits, citations=[])
    checks[key] = tests


add("billing-anchor", "logic", "nextBill",
    "修复 nextBill，按原始账单日 anchorDay 计算下一个自然月的账单日。短月截到月末，之后恢复原日。非法锚点（不在 1 到 31）抛 IllegalArgumentException。",
    """
    eq(billing.CalendarPlan.nextBill(LocalDate.of(2024,1,31),31), LocalDate.of(2024,2,29));
    eq(billing.CalendarPlan.nextBill(LocalDate.of(2024,2,29),31), LocalDate.of(2024,3,31));
    eq(billing.CalendarPlan.nextBill(LocalDate.of(2023,1,30),30), LocalDate.of(2023,2,28));
    eq(billing.CalendarPlan.nextBill(LocalDate.of(2025,12,27),3), LocalDate.of(2026,1,3));
    for (int d : new int[]{0, 32}) {
        try { billing.CalendarPlan.nextBill(LocalDate.of(2024,1,1),d); throw new AssertionError(); }
        catch (IllegalArgumentException ok) {}
    }
    """, ("billing/CalendarPlan.java", "return current.plusMonths(1);", """if (anchorDay < 1 || anchorDay > 31) throw new IllegalArgumentException();
        LocalDate next = current.plusMonths(1);
        return next.withDayOfMonth(Math.min(anchorDay, next.lengthOfMonth()));"""))

add("atomic-stock", "logic", "reserveBatch",
    "修复 reserveBatch。按顺序预占，重复 SKU 要累加。任一 SKU 不存在、数量非正、累计库存不足（含溢出）或两数组长度不同都返回 false 且原库存不变。成功才统一扣款，空批次成功。",
    """
    var inv = new HashMap<>(Map.of("A",5,"B",7));
    var init = Map.copyOf(inv);
    for (int[] bad : new int[][]{{4,2},{1,-1},{1,0},{1},{2,Integer.MAX_VALUE}}) {
        eq(stock.Inventory.reserveBatch(inv,new String[]{"A","A"},bad),false); eq(inv,init);
    }
    eq(stock.Inventory.reserveBatch(inv,new String[]{"A","X"},new int[]{1,2}),false); eq(inv,init);
    eq(stock.Inventory.reserveBatch(inv,new String[0],new int[0]),true);
    eq(stock.Inventory.reserveBatch(inv,new String[]{"A","A","B"},new int[]{1,4,6}),true);
    eq(inv,Map.of("A",0,"B",1));
    """, ("stock/Inventory.java", """for (int i = 0; i < skus.length; i++) {
            int left = stock.getOrDefault(skus[i], 0) - quantities[i];
            if (left < 0) return false;
            stock.put(skus[i], left);
        }""", """if (skus.length != quantities.length) return false;
        var next = new java.util.HashMap<>(stock);
        for (int i = 0; i < skus.length; i++) {
            int q = quantities[i];
            if (q <= 0 || next.getOrDefault(skus[i], 0) < q) return false;
            next.put(skus[i], next.get(skus[i]) - q);
        }
        stock.putAll(next);"""))

add("cent-allocation", "logic", "splitCents",
    "修复 splitCents，非负 long 分值按非负 int 权重精确分摊。先按比例向下取整，剩余分按小数余数从大到小逐人加一，同余时原下标小的优先。权重和为零返回全零。不得溢出、用浮点或修改权重。",
    """
    eq(billing.Payout.splitCents(5,new int[]{1,1,1}),new long[]{2,2,1});
    eq(billing.Payout.splitCents(10,new int[]{2,0,1}),new long[]{7,0,3});
    eq(billing.Payout.splitCents(3,new int[]{0,0}),new long[]{0,0});
    int[] w={Integer.MAX_VALUE,Integer.MAX_VALUE};
    eq(billing.Payout.splitCents(Long.MAX_VALUE,w),new long[]{1L<<62,(1L<<62)-1});
    eq(w,new int[]{Integer.MAX_VALUE,Integer.MAX_VALUE});
    eq(billing.Payout.splitCents(11,new int[]{1,3,2}),new long[]{2,5,4});
    """, ("billing/Payout.java", """int sum = 0;
        for (int weight : weights) sum += weight;
        long[] result = new long[weights.length];
        for (int i = 0; i < weights.length; i++) {
            result[i] = cents * weights[i] / sum;
        }""", """long[] result = new long[weights.length];
        long total = java.util.Arrays.stream(weights).asLongStream().sum();
        if (total == 0) return result;
        long[] rem = new long[weights.length];
        long left = cents;
        for (int i = 0; i < weights.length; i++) {
            var qr = java.math.BigInteger.valueOf(cents).multiply(java.math.BigInteger.valueOf(weights[i]))
                    .divideAndRemainder(java.math.BigInteger.valueOf(total));
            result[i] = qr[0].longValueExact();
            left -= result[i];
            rem[i] = qr[1].longValueExact();
        }
        for (; left > 0; left--) {
            int best = 0;
            for (int j = 1; j < rem.length; j++) if (rem[j] > rem[best]) best = j;
            result[best]++;
            rem[best] = -1;
        }"""))

add("stable-cursor", "logic", "pageAfter",
    "修复 pageAfter，输入无序，按 time 再按 id 升序分页。只取严格大于复合游标的记录，游标为空从头开始。limit 非正返回空。不要改动原列表，注意极值。",
    """
    var a=new orders.Timeline.Entry(1,1); var b=new orders.Timeline.Entry(1,2);
    var c=new orders.Timeline.Entry(Long.MAX_VALUE,0); var d=new orders.Timeline.Entry(Long.MIN_VALUE,0);
    var events=List.of(c,b,d,a);
    eq(orders.Timeline.pageAfter(events,a,2),List.of(b,c));
    eq(orders.Timeline.pageAfter(events,null,3),List.of(d,a,b));
    eq(orders.Timeline.pageAfter(events,b,-1),List.of());
    eq(orders.Timeline.pageAfter(events,c,5),List.of());
    """, ("orders/Timeline.java", """return events.stream()
                .filter(e -> cursor == null || e.time() > cursor.time())
                .limit(limit)""", """var order = java.util.Comparator.comparingLong(Entry::time).thenComparingInt(Entry::id);
        return events.stream().sorted(order)
                .filter(e -> cursor == null || order.compare(e, cursor) > 0)
                .limit(Math.max(0, limit))"""))

add("saturating-delay", "logic", "delayMillis",
    "修复 delayMillis 的溢出，返回 min(ceiling, base × 2 的 attempt 次方)。所有参数非负，可能达到类型上限，禁止用浮点或按 attempt 大小分配内存。",
    """
    eq(queue.Backoff.delayMillis(5,2,100),20L);
    eq(queue.Backoff.delayMillis(0,Integer.MAX_VALUE,19),0L);
    eq(queue.Backoff.delayMillis(1,Integer.MAX_VALUE,19),19L);
    eq(queue.Backoff.delayMillis(Long.MAX_VALUE,2,500),500L);
    eq(queue.Backoff.delayMillis(1,62,Long.MAX_VALUE),1L<<62);
    eq(queue.Backoff.delayMillis(1,63,Long.MAX_VALUE),Long.MAX_VALUE);
    """, ("queue/Backoff.java", "return Math.min(ceiling, base * (1L << attempt));",
          """if (base == 0) return 0;
        if (attempt >= 63 || base > (ceiling >> attempt)) return ceiling;
        return base << attempt;"""))

add("journal-reversal", "logic", "netPosted",
    "修正 netPosted。流水按到达顺序排列，同一币种同一 id 只以最后一条记录为准，币种忽略大小写，id 区分大小写。仅累加最终状态为 POSTED 的记录，负数代表冲销。",
    """
    var list=List.of(new billing.Journal.Posting("A","USD","POSTED",100),
        new billing.Journal.Posting("a","USD","POSTED",40),new billing.Journal.Posting("A","usd","VOID",100),
        new billing.Journal.Posting("a","EUR","POSTED",1),new billing.Journal.Posting("B","USD","POSTED",7),
        new billing.Journal.Posting("B","USD","POSTED",-10),new billing.Journal.Posting("C","USD","PENDING",80));
    eq(billing.Journal.netPosted(list,"usd"),30L);
    eq(billing.Journal.netPosted(list,"eur"),1L);
    eq(billing.Journal.netPosted(list,"CNY"),0L);
    """, ("billing/Journal.java", """return history.stream()
                .filter(p -> p.currency().equals(currency))
                .mapToLong(Posting::cents).sum();""", """var last = new java.util.HashMap<String, Posting>();
        for (Posting p : history) if (currency.equalsIgnoreCase(p.currency())) last.put(p.id(), p);
        return last.values().stream().filter(p -> p.state().equals("POSTED")).mapToLong(Posting::cents).sum();"""))

add("freight-migration", "refactor", "postage",
    "把 Freight.postage 替换为 freight(int net, boolean remote)，删除旧方法并迁移所有调用。净额满 5000 免基础运费，否则 500。偏远区再加 200。购物篮按券后不低于零的净额计算，发票仅 REMOTE（忽略大小写）算偏远，null 按普通。保留外层接口。",
    """
    eq(shipping.Freight.freight(5000,true),200);
    eq(web.Basket.payable(5100,200,false),5400);
    eq(web.Basket.payable(5000,0,true),5200);
    eq(web.Basket.payable(10,30,true),700);
    eq(orders.Invoice.delivery(4900,"remote"),700);
    eq(orders.Invoice.delivery(5000,null),0);
    removed(shipping.Freight.class,"postage");
    """, ("shipping/Freight.java","postage(int subtotal) {\n        return subtotal > 5000 ? 0 : 500;",
          "freight(int net, boolean remote) {\n        return (net >= 5000 ? 0 : 500) + (remote ? 200 : 0);"),
    ("web/Basket.java","Freight.postage(goods)","Freight.freight(net, remote)"),
    ("orders/Invoice.java","Freight.postage(net)",'Freight.freight(net, "REMOTE".equalsIgnoreCase(zone))'))

add("tenant-key", "refactor", "keyOf",
    "将 EventKey.keyOf 改成 scopedKey(String tenant, String event) 并移除旧入口，更新全部生产和消费端，外部方法签名不变。两部分都 trim，租户大小写保留，事件按 Locale.ROOT 转小写。返回租户的 Java 字符串长度、冒号、租户、冒号、事件，避免含冒号时串租户。",
    """
    Locale.setDefault(Locale.forLanguageTag("tr-TR"));
    eq(events.EventKey.scopedKey(" AcME "," ID:01 "),"4:AcME:id:01");
    eq(web.Ingress.accept("a:b","C"),"3:a:b:c");
    eq(queue.Consumer.consume("a","B:c"),"1:a:b:c");
    eq(queue.Consumer.consume(" X "," I "),web.Ingress.accept("X","i"));
    removed(events.EventKey.class,"keyOf");
    """, ("events/EventKey.java","keyOf(String event) {\n        return event.trim().toLowerCase();",
          """scopedKey(String tenant, String event) {
        String t = tenant.trim();
        return t.length() + ":" + t + ":" + event.trim().toLowerCase(java.util.Locale.ROOT);"""),
    ("web/Ingress.java","keyOf(externalId)","scopedKey(org, externalId)"),
    ("queue/Consumer.java","keyOf(event)","scopedKey(tenant, event)"))

add("business-day", "refactor", "ledgerDay",
    "将 Cutoff.ledgerDay 迁移到 businessDay(Instant instant, ZoneId zone)，移除旧方法并更新调用方，保持调用方的公开签名。以网点当地墙上时间 04:00 为日切，之前归前一自然日。考虑夏令时切换。",
    """
    eq(billing.Cutoff.businessDay(Instant.parse("2026-01-01T20:00:00Z"),ZoneId.of("Asia/Shanghai")),LocalDate.of(2026,1,2));
    eq(ops.Settlement.book(Instant.parse("2026-03-08T08:15:00Z"),ZoneId.of("America/New_York")),LocalDate.of(2026,3,8));
    eq(web.Receipt.day("2026-11-01T08:30:00Z","America/New_York"),"2026-10-31");
    eq(web.Receipt.day("2025-12-31T19:59:59Z","Asia/Shanghai"),"2025-12-31");
    removed(billing.Cutoff.class,"ledgerDay");
    """, ("billing/Cutoff.java","ledgerDay(Instant instant) {\n        return instant.atZone(ZoneOffset.UTC).toLocalDate();",
          """businessDay(Instant instant, ZoneId zone) {
        var local = instant.atZone(zone);
        return local.toLocalDate().minusDays(local.getHour() < 4 ? 1 : 0);"""),
    ("ops/Settlement.java","ledgerDay(when)","businessDay(when, branch)"),
    ("web/Receipt.java","ledgerDay(Instant.parse(isoInstant))","businessDay(Instant.parse(isoInstant), ZoneId.of(zoneId))"))

add("safety-stock", "refactor", "sellable",
    "把 Allocation.sellable 替换为 freeUnits(int onHand, int held, int safety)，移除旧方法并迁移所有调用点，保留外层签名。库存输入均非负，可达 int 最大值。可售量是现货减预占再减安全库存，至少为零。购物车非正请求一律不允许。",
    """
    eq(stock.Allocation.freeUnits(100,17,5),78);
    eq(ops.StockFeed.publish(0,Integer.MAX_VALUE,Integer.MAX_VALUE),0);
    eq(ops.StockFeed.publish(2,1,2),0);
    eq(orders.Cart.fits(8,11,2,1),true);
    eq(orders.Cart.fits(9,11,2,1),false);
    eq(orders.Cart.fits(0,10,1,1),false);
    removed(stock.Allocation.class,"sellable");
    """, ("stock/Allocation.java","sellable(int onHand, int held) {\n        return onHand - held;",
          "freeUnits(int onHand, int held, int safety) {\n        return (int) Math.max(0L, (long) onHand - held - safety);"),
    ("orders/Cart.java","requested <= Allocation.sellable(available, locked)",
     "requested > 0 && requested <= Allocation.freeUnits(available, locked, safety)"),
    ("ops/StockFeed.java","Allocation.sellable(stock, reserved)","Allocation.freeUnits(stock, reserved, buffer)"))

# The tariff sheet is input only. The two tasks use distant rows and different columns.
lanes = {f"R{i:03}": (450 + 11 * (i % 29), 65 + 7 * (i % 13), 1 + i % 6, 1 + i % 4)
         for i in range(1, 181)}
sheet = "以下是配送合同，按区号精确匹配。表头为区号、首公斤分、每续半公斤分、标准天数、节假日附加天数。\n" + "\n".join(
    f"区域 {r} | 首重 {a} | 续重 {b} | 时效 {c} | 节假日 +{d}" for r, (a,b,c,d) in lanes.items())


def lane_task(fees, regions):
    method = "freightCents" if fees else "etaDays"
    rules, tests = [], []
    for r in regions:
        a,b,c,d = lanes[r]
        expr = f"{a} + (int)(Math.max(0L, (long)grams - 501) / 500) * {b}" if fees else f"{c} + (holiday ? {d} : 0)"
        rules.append(f'            case "{r}" -> {expr};')
        if fees:
            for g in (1,1000,1001,1500,1501,5451):
                cost = a + ((max(0, g - 1000) + 499) // 500) * b
                tests.append(f'eq(shipping.Lane.freightCents("{r}",{g}),{cost});')
        else:
            tests += [f'eq(shipping.Lane.etaDays("{r}",false),{c});', f'eq(shipping.Lane.etaDays("{r}",true),{c+d});']
    tests.append(f'eq(shipping.Lane.{method}("R080",{"100" if fees else "false"}),-1);')
    contract = "首公斤以内按首重，超出部分每开始一个半公斤收一次续重。重量为 1 到 100000 克。" if fees else "普通日期返回标准天数，节假日加上对应的附加天数。"
    arg = "int grams" if fees else "boolean holiday"
    head = f"{method}(String region, {arg}) {{\n        return "
    add("lane-fee" if fees else "lane-eta", "context", method,
        sheet + f"\n只实现 Lane.{method}，只开放 {', '.join(regions)}。其他区号返回 -1。区号非空。" + contract,
        "\n".join(tests), ("shipping/Lane.java", head+"0;", head+"switch (region) {\n"+"\n".join(rules)+"\n            default -> -1;\n        };"))


lane_task(True, ["R003","R053","R101","R177"])
lane_task(False, ["R008","R067","R126","R179"])
