"""Synthetic tasks. Only the declared source files are copied into the IDE project."""
from pathlib import Path

fixtures = Path(__file__).parent / "fixtures"
pricing, checkout = "data/pricing.py", "app/checkout.py"
accounts, signup, session = "data/accounts.py", "app/signup.py", "app/session.py"
catalog, cart = "data/catalog.py", "app/cart.py"
expiry, cache = "data/expiry.py", "app/cache.py"
delivery, orders = "data/Delivery.kt", "app/Orders.kt"
limits, worker = "data/Limits.java", "app/Worker.java"
audit, event, banner, home = "data/audit.py", "app/event.py", "data/banner.py", "app/home.py"

cases = {}


def add(key, group, symbol, prompt, sources, edits=None, citations=None):
    assert key not in cases and len(sources) == len(set(sources))
    cases[key] = dict(id=key, group=group, symbol=symbol, prompt=prompt, sources=sources,
                      edits=edits or [], citations=citations or [])


def locate(key, symbol, *lines):
    paths = [path for path, _ in lines]
    add(key, "locate", symbol,
        f"找出 {symbol} 的定义和所有实际调用行。排除 import。只返回各处相对路径:行号，每个位置用反引号包裹。",
        paths, citations=[f"{path}:{line}" for path, line in lines])


locate("locate", "shipping_fee", (pricing, 1), (checkout, 5))
locate("email-sites", "normalize_email", (accounts, 1), (signup, 7), (session, 6))
locate("stock-sites", "available", (catalog, 1), (cart, 5))
locate("expiry-sites", "ttl_seconds", (expiry, 5), (cache, 5))
locate("cost-sites", "deliveryCost", (delivery, 5), (orders, 7))
locate("cursor-sites", "nextPage", (delivery, 7), (orders, 9))
locate("retry-sites", "canRetry", (limits, 4), (worker, 7))
locate("port-sites", "acceptsPort", (limits, 12), (worker, 11))


def change(path, before, after):
    return dict(path=path, op="modify", before=before, after=after)


def rename(key, old, new, *paths):
    add(key, "rename", old, f"将 {old} 函数改名为 {new}，更新所有导入和调用。只改标识符，保持格式和文件名。",
        list(paths), [change(path, old, new) for path in paths])


rename("rename", "shipping_fee", "delivery_fee", pricing, checkout)
rename("rename-email", "normalize_email", "canonical_email", accounts, session, signup)
rename("rename-availability", "available", "sellable_units", catalog, cart)
rename("rename-expiry", "still_valid", "is_fresh", expiry, cache)
rename("rename-cursor", "nextPage", "nextOffset", delivery, orders)
rename("rename-port", "acceptsPort", "isValidPort", limits, worker)


def fix(key, symbol, path, instruction, before, after):
    add(key, "fix", symbol, f"修复 {symbol}。{instruction}。只修改出错的表达式，保留其余代码和格式。",
        [path], [change(path, before, after)])


fix("boundary", "shipping_fee", pricing, "订单满 100 免运费", "> 100", ">= 100")
fix("email-case", "normalize_email", accounts, "去除首尾空白后统一转小写", "upper()", "lower()")
fix("handle-length", "valid_handle", accounts, "恰好三个字符也应合法", "> 3", ">= 3")
fix("login-limit", "login_allowed", accounts, "第五次失败后不允许继续登录", "<= 5", "< 5")
fix("reserved-stock", "available", catalog, "待履约订单应从库存中扣除，不做取整或截断", "stock + pending", "stock - pending")
fix("low-stock", "needs_restock", catalog, "只有不足 10 件才需要补货", "<= 10", "< 10")
fix("subtotal", "total_price", catalog, "金额应是单价乘以数量", "price + quantity", "price * quantity")
fix("expired", "still_valid", expiry, "到达过期时刻立即失效", "<= expires", "< expires")
fix("seconds", "ttl_seconds", expiry, "修正分钟到秒的换算系数", "* 100", "* 60")
fix("free-limit", "deliveryCost", delivery, "等于免费门槛时应免运费", "> FREE_LIMIT", ">= FREE_LIMIT")
fix("pagination", "nextPage", delivery, "下一页偏移量应增加整页的大小", "offset + 1", "offset + size")
fix("retry-count", "canRetry", limits, "累计失败三次时必须停止重试", "<= 3", "< 3")
fix("milliseconds", "delayMs", limits, "修正从秒到毫秒的换算系数", "seconds * 100", "seconds * 1000")
fix("last-port", "acceptsPort", limits, "允许最大端口 65535，其他边界不变", "< 65535", "<= 65535")


def create_test(key, symbol, source, path, assertions):
    module = source[:-3].replace("/", ".")
    body = f"from {module} import {symbol}\n\n\ndef test_{symbol}():\n" + "".join(
        f"    assert {symbol}({args}) == {result}\n" for args, result in assertions)
    values = "、".join(args for args, _ in assertions)
    add(key, "test", symbol, f"检查 {symbol} 当前实现，只新建 {path}。使用 from ... import {symbol}，定义无参函数 test_{symbol}。"
        f"依次测试参数 {values}，每行使用 assert {symbol}(参数) == 预期值，布尔值用 True 或 False。不要添加其他代码。",
        [source], [dict(path=path, op="create", after=body)])


create_test("test", "shipping_fee", pricing, "app/test_pricing.py", [("99", 10), ("101", 0)])
create_test("test-login", "login_allowed", accounts, "app/test_login.py", [("0", True), ("6", False)])
create_test("test-restock", "needs_restock", catalog, "app/test_stock.py", [("1", True), ("15", False)])
create_test("test-ttl", "still_valid", expiry, "app/test_valid.py", [("4, 5", True), ("6, 5", False)])

add("rename-module", "path", "audit_tag", "将 audit_tag 的定义文件改名为 tags.py，用 rename，更新导入，保留原有格式和函数名。",
    [audit, event], [dict(op="rename", path=audit, destination="data/tags.py"), change(event, "data.audit", "data.tags")])
add("move-module", "path", "banner_text", "把 banner_text 定义文件移到 app/banner.py，用 move，更新导入，保持绝对导入及原有格式。",
    [banner, home], [dict(op="move", path=banner, destination="app/banner.py"), change(home, "data.banner", "app.banner")])

add("email-and-handle", "combined", "normalize_email", "让 normalize_email 去空白后转小写，同时让 valid_handle 接受长度恰为 3 的名字。仅改两处表达式。",
    [accounts], [change(accounts, "upper()", "lower()"), change(accounts, "> 3", ">= 3")])
add("retry-policy", "combined", "canRetry", "将 canRetry 更名为 mayRetry，更新所有调用，同时改为第三次失败即停止重试。只替换名称与比较符。",
    [limits, worker], [change(limits, "canRetry", "mayRetry"), change(worker, "canRetry", "mayRetry"), change(limits, "<= 3", "< 3")])

sources = {}
for task in cases.values():
    for path in task["sources"]:
        file = fixtures / path
        if file.resolve() != file.absolute() or not file.is_file():
            raise ValueError("Invalid fixture " + path)
        sources[path] = file.read_text(encoding="utf-8")
    for ref in task["citations"]:
        path, line = ref.rsplit(":", 1)
        assert task["symbol"] in sources[path].splitlines()[int(line)-1], ref
    for edit in task["edits"]:
        if edit["op"] == "modify":
            assert edit["before"] in sources[edit["path"]], task["id"]
