"""Small, compilable dependency graphs. Mark expressions only, never imports or lexical decoys."""
from routing.release_bank import Scenario


def locate(lang, family, symbol, high, problem, origin, modules, aliases=()):
    c = Scenario(lang, "retrieval", family, symbol, high, problem, origin)
    refs = []
    for label, body in modules.items():
        module, stem = label.split("/")
        code = body.replace("@root", f"data.{c.pkg}").replace("@client", f"app.{c.pkg}")
        path = c.source(module, stem, code.replace("`", ""))
        line = 1 if lang == "py" else 3
        refs.extend(f"{path}:{i}" for i, text in enumerate(code.splitlines(), line) if "`" in text)
    prompt = (f"{problem}。定位 data 模块中 {symbol} 的声明和工程中直接调用该声明的全部代码行，"
              "含别名、限定名与嵌套调用。排除其他同名定义及其调用、导入、注释、字符串文本、仅取函数值的行。"
              "只输出用反引号包裹的相对路径:行号，每行位置仅列一次。")
    cite = [f"`{ref}`" for ref in refs]
    c.finish(prompt, citations=refs, aliases=aliases, answer=" ".join(cite), fault=" ".join(cite[1:]))


locate("py", "decorated-jobs", "queue_job", False, "请查找注册任务的装饰器使用点", "decorator factory", {
    "data/bus": """`def queue_job(topic):
    def wrap(fn):
        return fn
    return wrap""",
    "app/imports": """from @root.bus import queue_job as hook
`@hook("csv")
def sync(): pass""",
    "app/dump": """from @root import bus
alias = bus.queue_job
`@bus.queue_job(
    "dump"
)
def upload(): pass""",
    "app/legacy": """def queue_job(topic): return None
sample = queue_job("old")""",
}, ("hook",))

locate("py", "resource-scope", "write_lease", True, "检查共享写入锁的作用范围", "context manager", {
    "data/lock": """from contextlib import contextmanager
@contextmanager
`def write_lease(key):
    yield key""",
    "app/index": """from @root.lock import write_lease
def patch():
    `with write_lease('a') as a, write_lease('b') as b:
        return a + b""",
    "app/collect": """import @root.lock as locker
def drop():
    `with locker.write_lease("cold"):
        pass""",
    "app/memory": """from @root.lock import write_lease
def simulated(write_lease):
    return write_lease('local')""",
})

locate("py", "computed-key", "tenant_prefix", True, "核对租户命名空间拼接风险", "formatted expression", {
    "data/key": """`def tenant_prefix(name):
    return name.lower() + '/'""",
    "app/labels": """from @root.key import tenant_prefix as prefix_for
def label(name, key):
    `return f"{prefix_for(name)}{key}" """,
    "app/cache": """from @root.key import tenant_prefix
def purge(tenants, keys):
    `return {tenant_prefix(t) + k for t in tenants for k in keys}""",
    "app/demo": """from @root.key import tenant_prefix
template = "{tenant_prefix(user)}"
class Stub:
    def tenant_prefix(self, u): return u
unused = Stub().tenant_prefix("joe")""",
}, ("prefix_for",))

locate("py", "yield-chain", "page_pieces", False, "确认哪些适配层会实际展开分页", "generator delegation", {
    "data/pages": """`def page_pieces(values):
    yield from enumerate(values)""",
    "app/stage": """from @root.pages import page_pieces
def pack(rows):
    `yield from page_pieces(rows)""",
    "app/presenter": """from @root import pages as cmds
def show(rows):
    `return next(cmds.page_pieces(rows), None)""",
    "app/table": """from @root.pages import page_pieces
options = {"hook": page_pieces}""",
})

locate("kt", "receiver-clash", "channelKey", True, "检查持久化频道的扩展函数接收者", "Kotlin member dispatch", {
    "data/Key": '`fun String.channelKey() = "remote/" + this',
    "app/Archive": """import @root.channelKey
class Local { fun channelKey() = "local" }
fun cache(room: Local) = room.channelKey()
`fun archive(room: String) = room.channelKey()""",
    "app/Remote": """import @root.channelKey as persisted
`fun notify(name: String?) = name?.persisted()""",
    "app/Copy": """import @root.channelKey
val delegate = String::channelKey""",
}, ("persisted",))

locate("kt", "annotation-value", "labelBuckets", False, "确认标签分组被用于哪些集合操作", "Kotlin named argument", {
    "data/Labels": "`fun labelBuckets(word: String) = word.length % 3",
    "app/Grouping": """import @root.labelBuckets
`fun group(data: List<String>) = data.groupBy(keySelector = { labelBuckets(word = it) })""",
    "app/Printing": """import @root.*
`fun printLabels(words: List<String>) = words.mapIndexed { i, s -> i to labelBuckets(s) }""",
    "app/Registry": """import @root.labelBuckets
val slot = ::labelBuckets
fun note() = "labelBuckets(word)" """,
})

locate("kt", "token-fallback", "stampPermit", True, "梳理写权限票据缺省值和刷新点", "Kotlin companion and local shadow", {
    "data/Permit": """object Gate {
    `fun stampPermit(n: Int) = n + 1
}""",
    "app/Config": """import @root.Gate
data class Options(
    `val ticket: Int = Gate.stampPermit(0)
)""",
    "app/Refresh": """import @root.Gate.stampPermit as freshTicket
`fun refresh(old: Int?) = old?.let { freshTicket(it) } ?: freshTicket(0)""",
    "app/Stub": """fun dry(n: Int): Int {
    fun stampPermit(v: Int) = v
    return stampPermit(n)
}""",
}, ("freshTicket",))

locate("kt", "lazy-description", "headerCaption", False, "检查延迟构造的标题文案", "Kotlin lazy and template", {
    "data/Caption": '`fun headerCaption() = "Home"',
    "app/Main": """import @root.headerCaption
val title by lazy {
    `headerCaption()
}""",
    "app/Line": """import @root.headerCaption
`fun line(id: Int) = "${headerCaption()}: $id" """,
    "app/Manual": 'val demo = "call headerCaption() on demand"',
})

locate("java", "handler-catch", "logDrop", False, "找出被拒记录的处理位置", "Java multi catch", {
    "data/Trail": """public final class Trail {
    `public static String logDrop(Throwable x) { return x.getMessage(); }
}""",
    "app/Read": """import static @root.Trail.logDrop;
public class Read {
    String run(String input) {
        try { return Integer.valueOf(input).toString(); }
        `catch (NumberFormatException | NullPointerException x) { return logDrop(x); }
    }
}""",
    "app/Listen": """import @root.Trail;
public class Listen {
    `java.util.function.Function<Throwable,String> onError = x -> Trail.logDrop(x);
    java.util.function.Function<Throwable,String> fallback = Trail::logDrop;
}""",
})

locate("java", "nested-codec", "canonicalId", True, "核验用户唯一标识的规范化边界", "Java nested class import", {
    "data/Names": """public class Names {
    public static class Codec {
        `public static String canonicalId(String raw) { return raw.strip(); }
    }
}""",
    "app/Client": """import @root.Names.Codec;
public record Client(String key) {
    `public Client { key = Codec.canonicalId(key); }
}""",
    "app/Batch": """import static @root.Names.Codec.*;
public class Batch {
    `String[] keys = {canonicalId("x"), canonicalId(" y")};
}""",
    "app/Mock": """public class Mock {
    String canonicalId(String raw) { return raw; }
    String test() { return canonicalId("local"); }
}""",
})

locate("java", "future-copy", "persistCopy", True, "查明归档写入的异步入口", "Java executor callbacks", {
    "data/Store": """public class Store {
    `public static int persistCopy(int id) { return id + 1; }
}""",
    "app/Async": """import @root.Store;
import java.util.concurrent.*;
public class Async {
    `CompletableFuture<Integer> task = CompletableFuture.supplyAsync(() -> Store.persistCopy(4));
}""",
    "app/Deferred": """import static @root.Store.persistCopy;
public class Deferred {
    java.util.concurrent.Callable<Integer> op = new java.util.concurrent.Callable<>() {
        `public Integer call() { return persistCopy(7); }
    };
}""",
    "app/Hint": """public class Hint {
    // persistCopy(5)
    String note = "persistCopy(0)";
}""",
})

locate("java", "branch-fallback", "toPalette", False, "请查清主题值转换发生在哪些分支", "Java switch expressions", {
    "data/Color": """public class Color {
    `public static int toPalette(int level) { return level & 255; }
}""",
    "app/Theme": """import static @root.Color.toPalette;
public class Theme {
    int shade(String mode) {
        return switch(mode) {
            `case "night" -> toPalette(3);
            `default -> { yield toPalette(300); }
        };
    }
}""",
    "app/Badge": """import @root.Color;
public class Badge {
    `int badge(boolean on) { return on ? Color.toPalette(4) : -1; }
}""",
})
