package dev.luke.assistant

import java.time.LocalDate
import java.util.concurrent.Executors

internal fun predictionChecks(verify: (Boolean) -> Unit) {
    fun change(old: String, new: String, ext: String): SignatureEdit? {
        val header = CallableHeader.at(old, ext, old.indexOf('(')) ?: return null
        return header.change(old, new, ext)
    }
    val old = "fun loadUser(id: Long) = get(id)"
    val after = "fun loadUser(id: Long, source: Source) = get(id)"
    val edit = checkNotNull(change(old, after, "kt"))
    fun preview(call: String, ext: String = "kt", name: String = "loadUser", delta: SignatureEdit = edit) =
        delta.atCall(call, call.lastIndexOf(name) until call.lastIndexOf(name) + name.length, ext)
    val local = "fun show(id: Long, source: Source) = loadUser(id)"
    val addition = checkNotNull(preview(local))
    verify(addition.preview(local) == "fun show(id: Long, source: Source) = loadUser(id, source)")
    verify(addition.options.isEmpty())
    val inferred = local.replace("source:", "currentSource:")
    val options = checkNotNull(preview(inferred))
    verify(options.replacement == null && options.options == listOf("currentSource"))
    verify(options.complete("currentSource")?.preview(inferred) ==
        "fun show(id: Long, currentSource: Source) = loadUser(id, currentSource)")
    for (bad in listOf("unknown", "currentSource)", "currentSource; doMore()", "currentSource\nextra", "\u0000"))
        verify(options.complete(bad) == null)
    verify(preview("fun show(id: Long) = loadUser(id)")?.options?.isEmpty() == true)
    verify(preview("fun show(id: Long) = loadUser(id)")?.replacement == null)
    verify(preview("loadUser(id, source)") == null)
    verify(preview("// loadUser(5)") == null)
    verify(preview("val s = \"loadUser(5)\"") == null)
    verify(preview("fun f(x: Long, source: Bad) = loadUser(x)")?.replacement == null)
    for (name in listOf("payload", "resource", "unrelated", "raw")) {
        verify(preview("fun f(x: Long, $name: Source) = loadUser(x)")?.options?.isEmpty() == true)
    }
    verify(preview("fun f(x: Long, current_source: Source) = loadUser(x)")?.options == listOf("current_source"))
    verify(preview("fun f(x: Long, source: Source) { val source = other; loadUser(x) }")?.replacement == null)
    verify(preview("fun f(x: Long, source: Source) = loadUser(id = x)")?.replacement == null)
    verify(preview("fun f(x: Long, source: Source) = loadUser(nested(2, x))")?.preview(
        "fun f(x: Long, source: Source) = loadUser(nested(2, x))") ==
        "fun f(x: Long, source: Source) = loadUser(nested(2, x), source)")
    verify(change(old, old.replace("id: Long", "id: Long, source: Source = Source.AUTO"), "kt") == null)
    verify(change(old, after.replace("get(id)", "other(id)"), "kt") == null)
    verify(change(old, old.replace("id: Long", "id: Long, "), "kt") == null)
    verify(change(old, old, "kt") == null)
    val rename = checkNotNull(change(old, old.replace("loadUser", "fetchUser"), "kt"))
    val member = "val result = service.loadUser(x)"
    verify(preview(member, delta = rename)?.preview(member) == "val result = service.fetchUser(x)")
    verify(preview("alias(x)", name = "alias", delta = rename) == null)
    val py = checkNotNull(change("def work(id):", "def work(id, source):", "py"))
    verify(preview("def show(uid, resource):\n    return work(uid)", "py", "work", py)?.options?.isEmpty() == true)
    val p = "def show(id, source):\n    return work(id)"
    verify(preview(p, "py", "work", py)?.preview(p) == "def show(id, source):\n    return work(id, source)")
    val java = checkNotNull(change("static int pay(int n) {", "static int pay(int n, String ref) {", "java"))
    val j = "int show(int n, String ref) { return pay(n); }"
    verify(preview(j, "java", "pay", java)?.preview(j) == "int show(int n, String ref) { return pay(n, ref); }")
    verify(CallableHeader.at("// fun test(x: Foo)", "kt", 11) == null)

    val quota = PredictionUsage()
    val day = LocalDate.of(2027, 1, 1)
    val pool = Executors.newFixedThreadPool(4)
    try {
        val claims = List(45) { pool.submit<Boolean> { quota.claim(day) } }.count { it.get() }
        verify(claims == 20)
        verify(quota.summary(day).contains("20/20"))
        val fresh = PredictionUsage().apply { loadState(quota.state) }
        verify(!fresh.claim(day))
        fresh.releaseUnsent(day)
        verify(fresh.claim(day) && !fresh.claim(day))
        verify(fresh.claim(day.plusDays(1)))
        fresh.releaseUnsent(day)
        verify(fresh.summary(day.plusDays(1)).contains("1/20"))
        fresh.record(day, Charge("1.50".toBigDecimal(), "USD", "reported"))
        verify(!fresh.summary(day.plusDays(1)).contains("USD"))
        fresh.record(day.plusDays(1), Charge("0.0025".toBigDecimal(), "USD", "reported"))
        verify(fresh.summary(day.plusDays(1)).contains("0.0025"))
    } finally { pool.shutdownNow() }
}
