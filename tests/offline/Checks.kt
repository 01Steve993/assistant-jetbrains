package dev.luke.assistant

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.*

private var assertions = 0
private fun verify(value: Boolean) {
    check(value)
    assertions++
}

private fun model() {
    val c = Config()
    verify(!c.canSendCode() && !c.copy(configured = true).canSendCode())
    verify(!c.copy(dataConsent = true).canSendCode())
    verify(c.copy(configured = true, dataConsent = true).canSendCode())
    val e = c.target(false)
    verify(e.uri(false).toString() == "https://api.deepseek.com/beta/completions")
    verify(e.uri(true).path == "/chat/completions" && c.target(true).keyId == e.keyId)
    val local = c.copy(fill = Profile(Backend.OLLAMA, Backend.OLLAMA.base, "coder")).target(false)
    verify(local.keyId != e.keyId && local.uri(false).path == "/api/generate")
    verify(c.copy(share = false).target(false).keyId != e.keyId)
    for (bad in listOf("http://remote.test", "https://user:pass@remote.test", "https://example.com/?key=x", "broken")) {
        verify(runCatching { local.copy(address = bad).uri(true) }.isFailure)
    }
    val payload = JsonParser.parseString(Client.payload(e, null, Infill("left\n", "right"))).asJsonObject
    verify(payload["prompt"].asString == "left\n" && payload["suffix"].asString == "right")
    verify(payload["model"].asString == e.model && payload["stream"].asBoolean && payload["max_tokens"].asInt == 128)
    verify(Client.payload(e, listOf(Turn("user", "Hi")), null).contains("disabled"))
    val session = com.google.gson.Gson().fromJson("""
        {"id":"previous","items":[{"prompt":"first","answer":"reply","service":"https://api.deepseek.com",
        "model":"deepseek-flash","files":["src/A.kt"],"edit":false,"complete":true}]}
    """, Conversation::class.java)
    verify(!session.editing && session.items.single().answer == "reply" && session.items.single().rounds == 0)
    verify(e.keyId == "dev.luke.assistant/chat/https://api.deepseek.com")
    val old = Exchange("old", "answer", e.base, "m", listOf("src/A.kt"), false, true)
    val edit = old.copy(edit = true, prompt = "请帮我给注册入口添加邮箱校验，补充测试")
    val split = session.copy(items = mutableListOf(old, edit, old.copy(prompt = "about A")), editing = true).byMode()
    verify(split.size == 2 && split.first().items == listOf(edit) && split.first().title == "给注册入口添加邮箱校验")
    verify(split.last().items.map { it.prompt } == listOf("old", "about A") && split.last().id == session.id)
    verify(split.first().id != split.last().id && split.flatMap { it.byMode() } == split)
    verify(localTitle("逐行解释当前文件的代码，包括语法", "app/utils.py") == "逐行解释utils.py的代码")
    verify(shortTitle("<html>") == null && shortTitle("多行\n内容") == null)
    fun count(files: List<String>, server: Endpoint = e, editing: Boolean = false) = runBlocking {
        val memory = Messages(listOf(old), server, editing, 4096) { it in files }
        memory.plan("?", emptyList(), "test").size
    }
    verify(count(listOf("src/A.kt")) == 4)
    verify(count(emptyList()) == 2)
    verify(count(listOf("src/A.kt"), local) == 2)
    verify(count(listOf("src/A.kt"), editing = true) == 2)
    runBlocking {
        val many = List(9) { old.copy(prompt = "Q$it") }
        val memory = Messages(many, e, false, 4096) { true }
        val turns = memory.plan("latest", emptyList(), "rules")
        verify(turns.size == 20 && turns[1].content == "Q0" && !memory.compressed)
        val step = memory.plan("latest", listOf("F1 main.kt L1-L3"), "rules")
        val next = memory.plan("latest", listOf("F1 main.kt L1-L3", "Tool search_code (abc)\nhit"), "rules")
        verify(turns.dropLast(1) == next.dropLast(1) && step.last().content.startsWith(turns.last().content))
        verify(next.last().content.startsWith(step.last().content))
        val inputs = listOf("F1 path.kt L1-L50\n" + "A".repeat(9000), "Tool read_file (b)\nF2 b.kt L1-L30\n" + "B".repeat(8000))
        val smaller = memory.plan("latest", inputs, "rules")
        verify(memory.compressed && "F1 path.kt" in smaller.last().content && "F2 b.kt" in smaller.last().content)
        verify(smaller.last().content.startsWith("用户要求\nlatest") && smaller.sumOf { Context.units(it.content) + 8 } + memory.output <= 4096)
        val blocked = Messages(many + old.copy(files = listOf(".env")) + old, e, false, 4096) { it != ".env" }
        verify(blocked.plan("last", emptyList(), "rules").size == 4)

        val tail = listOf(old.copy(prompt = "Keep the public API", answer = "A".repeat(1200)),
            old.copy(prompt = "Now use Plan B", answer = "B".repeat(1200)))
        val tools = List(25) { "Tool read_file ($it)\nF$it a.kt L1-L50\n" + "T".repeat(600) } +
            "Tool read_file (last)\nF26 target.kt L1-L20\n" + "latest line\n".repeat(30)
        val trimmed = Messages(tail, e, false, 4096) { true }.plan("go", tools, "rules") { _, _ ->
            error("Summarized recent instructions before trimming old tool output")
        }
        verify(trimmed.drop(1).dropLast(1).map { it.content } == tail.flatMap { listOf(it.prompt, it.answer) })
        verify(tools.last() in trimmed.last().content)
        verify(trimmed.sumOf { Context.units(it.content) + 8 } + 2048 <= 4096)
        val current = "F1 active.kt L1-L200\n" + "current file ".repeat(1000)
        val shortRead = listOf(current, "Tool search_files (main)\nmain.kt")
        val available = Messages(emptyList(), e, false, 4096) { true }.plan("go", shortRead, "rules")
        verify(current.take(3000) in available.last().content && shortRead.last() in available.last().content)
        val budget = Messages(emptyList(), e, true, 4096) { true }
        val peers = mapOf("active.kt" to StyleExample("Peer.kt", "fun save() = runCatching { persist() }"))
        val full = budget.plan("go", shortRead, "rules", styles = peers)
        verify(full == available && budget.stylePaths.isEmpty())

        val long = List(40) { old.copy(prompt = "rule $it", answer = "padding".repeat(260)) } + tail.last()
        var summaries = 0
        val compressed = Messages(long, e, false, 4096) { true }
        val result = compressed.plan("go", emptyList(), "rules") { data, _ ->
            summaries++
            verify("rule 0\n" in data.last().content && tail.last().prompt !in data.last().content)
            verify(data.sumOf { Context.units(it.content) + 8 } + 2048 <= 4096)
            "inflated".repeat(2000)
        }
        verify(summaries == 1 && result.none { "inflated" in it.content } && result.any { "rule 0" in it.content })
        verify(result[result.lastIndex - 1].content == tail.last().answer)
        compressed.plan("go", tools, "rules") { _, _ -> error("Repeated summary in one task") }
        val verbose = tail.last().copy(answer = "detailed explanation ".repeat(1200))
        val shortened = Messages(listOf(verbose), e, false, 4096) { true }
            .plan("go", emptyList(), "rules") { _, _ -> error("Lost newest correction") }
        verify(shortened[1].content == verbose.prompt && shortened[2].content.endsWith("[已压缩]"))

        val saved = Messages(long, e, false, 4096) { true }
        val first = saved.plan("go", emptyList(), "rules") { _, _ -> "Keep the original goal" }
        verify(first[1].content.contains("Keep the original goal"))
        val extended = long + List(6) { old.copy(prompt = "change $it", answer = "unrelated ".repeat(175)) }
        val resumed = Messages(extended, e, false, 4096) { true }
        val second = resumed.plan("next", emptyList(), "rules") { data, _ ->
            verify("Keep the original goal" in data.last().content && "change 0" in data.last().content)
            verify("rule 0\n" !in data.last().content)
            "Updated decision"
        }
        verify("Updated decision" in second[1].content && second[second.lastIndex - 2].content == "change 5")
        val expanded = Messages(extended, e, false, 64000) { true }
        verify(expanded.plan("go", emptyList(), "rules").size == 2 * extended.size + 2 && !expanded.compressed)
        val pinned = long.mapIndexed { i, item -> item.copy(prompt = when (i) {
            12 -> "禁止修改计费规则"
            22 -> "Keep the existing API signature"
            17 -> "已拒绝删除旧入口"
            else -> item.prompt
        }) }
        val keep = Messages(pinned, e, false, 4096) { true }
        val memo = keep.plan("go", emptyList(), "rules") { _, _ -> "Hello" }[1].content
        verify("禁止修改计费规则" in memo && "Keep the existing API signature" in memo && "已拒绝删除旧入口" in memo)
        val localMemo = Messages(pinned.map { it.copy() }, e, false, 4096) { true }.plan("go", emptyList(), "rules")[1].content
        verify("禁止修改计费规则" in localMemo && "已拒绝删除旧入口" in localMemo)
        val revised = pinned.toMutableList().apply { this[12] = this[12].copy(prompt = "使用新接口") }
        val refreshed = Messages(revised, e, false, 4096) { true }.plan("go", emptyList(), "rules") { _, _ -> "Updated" }
        verify("Hello" !in refreshed[1].content)
        val cheapReplay = Tariff("USD", "manual") { _, _ -> TokenRates("0.1".toBigDecimal(), "50".toBigDecimal()) }
        val economic = Messages(long.map { it.copy() }, e, false, 4096) { true }
        val localNotes = economic.plan("go", emptyList(), "rules", tariff = cheapReplay) { _, _ ->
            error("Expensive summary should have used local compression")
        }
        verify(economic.compressed && localNotes.any { "rule 0" in it.content } && localNotes.any { it.content == "Now use Plan B" })
    }
}

private fun imageRequests() {
    val endpoint = Config().target(true)
    val turns = listOf(Turn("system", "rules"), Turn("user", "old"), Turn("assistant", "reply"), Turn("user", "describe"))
    val png = byteArrayOf(1, 2, 3)
    for (backend in Backend.entries) {
        val target = endpoint.copy(backend = backend, address = backend.base)
        val json = JsonParser.parseString(Client.payload(target, turns, null, images = listOf(png))).asJsonObject
        val messages = json.getAsJsonArray("messages")
        verify(messages.size() == 4 && messages[1].asJsonObject["content"].asString == "old")
        val last = messages.last().asJsonObject
        if (backend == Backend.OLLAMA) {
            verify(last["content"].asString == "describe" && last["images"].asJsonArray.single().asString == "AQID")
        } else {
            val parts = last.getAsJsonArray("content")
            verify(parts.first().asJsonObject["text"].asString == "describe")
            verify(parts.last().asJsonObject["image_url"].asJsonObject["url"].asString == "data:image/png;base64,AQID")
        }
        verify(!Client.payload(target, turns, null).contains("AQID"))
    }
    val choices = Catalog.parse("""{"data":[{"id":"a","architecture":{"input_modalities":["text"]}},
        {"id":"b","architecture":{"input_modalities":["image","text"]}},{"id":"c"}]}""", Backend.OPENROUTER)
    verify(choices.map { it.acceptsImages } == listOf(false, true, null))
    verify(runCatching { Client.payload(endpoint, turns.dropLast(1), null, images = listOf(png)) }.isFailure)
    runBlocking {
        val limited = Messages(emptyList(), endpoint, false, 4096, 2048) { true }
        verify(runCatching { limited.plan("hi", emptyList(), "rules") }.exceptionOrNull() is ServiceProblem)
    }
}

private fun reasoning() {
    fun chat(e: Endpoint) = JsonParser.parseString(Client.payload(e, listOf(Turn("user","Hello")), null)).asJsonObject
    val ds = Config()
    val original = ds.target(true)
    verify(original.efforts == listOf(Effort.NONE, Effort.LOW, Effort.HIGH, Effort.MAX))
    for (level in original.efforts) {
        val c = ds.withEffort(level)
        val e = c.target(true)
        val body = chat(e)
        verify(body["thinking"].asJsonObject["type"].asString == if (level == Effort.NONE) "disabled" else "enabled")
        verify(body["reasoning_effort"]?.asString == level.takeUnless { it == Effort.NONE }?.name?.lowercase())
        verify(body.has("max_tokens") && !body.has("max_completion_tokens"))
        verify(e.keyId == original.keyId && c.target(false) == ds.target(false))
        val fim = Client.payload(e, null, Infill("x", "y"))
        verify("thinking" !in fim && "reasoning_effort" !in fim)
    }
    val gpt = ds.withEffort(Effort.MAX).copy(chat = Profile(Backend.COMPATIBLE, Backend.COMPATIBLE.base, "gpt-6.3-astra"))
    val astra = gpt.target(true)
    val inline = Infill("fun answer() = ", "\nfun next() = 3", 128)
    val request = JsonParser.parseString(Client.payload(astra, null, inline)).asJsonObject
    verify(astra.uri(false).path == "/v1/chat/completions")
    verify(request.get("max_completion_tokens").asInt == 128 && request["reasoning_effort"].asString == "low")
    val deeper = JsonParser.parseString(Client.payload(astra.copy(effort = Effort.HIGH), null, inline)).asJsonObject
    verify(deeper["reasoning_effort"].asString == "high")
    val independent = gpt.copy(fill = gpt.chat).withFillEffort(Effort.HIGH)
    verify(independent.target(false).effort == Effort.HIGH && independent.target(true).effort == Effort.DEFAULT)
    verify(independent.copy(fill = gpt.chat.copy(model = "gpt-5")).target(false).effort == Effort.MINIMAL)
    verify(independent.copy(fill = gpt.chat.copy(model = "gpt-5.4")).target(false).effort == Effort.NONE)
    verify(independent.copy(fill = gpt.chat.copy(model = "gpt-4o")).target(false).fillEfforts.isEmpty())
    verify(ds.target(false).fillEfforts.isEmpty() && runCatching { ds.withFillEffort(Effort.LOW) }.isFailure)
    verify(gpt.withWindow(astra, 65000).window(astra.copy(model = "gpt-5")) == Context.DEFAULT_WINDOW)
    verify(!request.has("prompt") && !request.has("suffix") && !request.has("temperature"))
    val data = JsonParser.parseString(request["messages"].asJsonArray.last().asJsonObject["content"].asString).asJsonObject
    verify(data["prefix"].asString == inline.prefix && data["suffix"].asString == inline.suffix)
    val custom = astra.copy(address = "https://example.org/v1")
    verify(custom.uri(false).path == "/v1/completions" && "messages" !in Client.payload(custom, null, inline))
    val catalog = Catalog.openAIModels(listOf("gpt-5.4-mini-2026-03-17", "gpt-4.1", "gpt-6.3-astra",
        "gpt-audio", "gpt-4o-mini-tts", "gpt-image-1", "text-embedding-3-large").map { ModelInfo(it) })
    verify(catalog.filter { it.canFill }.map { it.id }.toSet() == setOf("gpt-5.4-mini-2026-03-17", "gpt-4.1", "gpt-6.3-astra"))
    val sse = """data: {"choices":[{"delta":{"content":"42"},"finish_reason":"stop"}]}
        |data: [DONE]
        |""".trimMargin()
    val completed = Client.read(sse.byteInputStream(), astra.backend, true) {}
    verify(completed.finished && completed.text == "42")
    verify(astra.efforts == listOf(Effort.DEFAULT, Effort.LOW, Effort.MEDIUM, Effort.HIGH, Effort.XHIGH))
    verify(!chat(astra).has("reasoning_effort"))
    val high = gpt.withEffort(Effort.XHIGH)
    val body = chat(high.target(true))
    verify(body["reasoning_effort"].asString == "xhigh" && !body.has("thinking"))
    verify(body["max_completion_tokens"].asInt > 4096 && !body.has("max_tokens"))
    verify(high.copy(chat = ds.chat).target(true).effort == Effort.MAX)
    verify(high.copy(chat = high.chat.copy(address = "https://example.org/v1")).target(true).effort == Effort.DEFAULT)
    verify(runCatching { high.withEffort(Effort.NONE) }.isFailure)
    val mini = high.copy(chat = high.chat.copy(model = "gpt-5.4-mini-2026-03-17"))
    verify(mini.target(true).effort == Effort.DEFAULT)
    verify(chat(mini.withEffort(Effort.NONE).target(true))["reasoning_effort"].asString == "none")
    verify(Effort.MINIMAL in astra.copy(model = "gpt-5").efforts)
    verify(Effort.XHIGH !in astra.copy(model = "gpt-5.1").efforts)
    verify(Effort.NONE !in astra.copy(model = "o3-mini").efforts)
    val unknown = astra.copy(address = "https://example.org/v1", model = "other")
    verify(unknown.efforts == listOf(Effort.DEFAULT) && chat(unknown).has("max_tokens"))
    verify(!chat(unknown).has("reasoning_effort") && !chat(unknown).has("thinking"))
    val ollama = Endpoint(Backend.OLLAMA, Backend.OLLAMA.base, "gpt-5", "chat")
    verify(ollama.efforts == listOf(Effort.DEFAULT) && chat(ollama)["options"].asJsonObject["num_predict"].asInt == 4096)
}

private fun guards() {
    val snapshot = Snapshot("src/A.kt", 2, "abcde", 1, 4)
    verify(snapshot.selection == "bcd" && snapshot.replace("Q") == "aQe")
    verify(snapshot.matches("src/A.kt", 2, "abcde"))
    verify(!snapshot.matches("src/B.kt", 2, "abcde"))
    verify(!snapshot.matches("src/A.kt", 3, "abcde"))
    verify(!snapshot.matches("src/A.kt", 2, "abcd!"))
    verify(Suggestions.clean("load())", ")",) == "load()")
    verify(Suggestions.clean("    ok()\r\n    pass\n", "") == "    ok()\n    pass")
    verify(Suggestions.clean("first()\r\n    load());\r\n    repo.lo", ");", capped = true) == "first()\n    load()")
    verify(Suggestions.clean("loadUs", "", capped = true).isEmpty())
    verify(Suggestions.clean("load()\n", "", capped = true) == "load()")
    verify(Suggestions.clean("```kt\ncode\n```", "").isEmpty())
    verify(Suggestions.clean("Here is the code:", "").isEmpty())
    verify(Suggestions.replacement("```kotlin\r\n    ok()\r\n```") == "    ok()")
    for (invalid in listOf("", "abc", "```py\nx", "```\nfoo\n```\n```\nbar\n```", "```diff\n--- a/A.kt\n+++ b/B.kt\n```")) {
        verify(Suggestions.replacement(invalid) == null)
    }
    val root = Files.createTempDirectory("deepseek-private")
    val other = Files.createTempFile("deepseek-other", ".kt")
    try {
        fun make(name: String, body: String = "") = root.resolve(name).also { it.parent.createDirectories(); it.writeText(body) }
        make(".aiignore", "*.test.kt\ninternal/**\n/secret-area")
        make(".gitignore", "generated/\n!generated/app.kt")
        make("src/.aiignore", "temp/\n**/archived??.py")
        val p = Privacy(root, "**/legacy/*")
        verify(p.allows(make("src/main/A.kt")))
        for (name in listOf("credentials.txt","id_ed25519",".env.production","local.properties","build/classes/a.kt",
            "user.p12","client.pem","src/.git/config","src/main/B.test.kt","internal/X.kt","src/temp/x.py","a/legacy/a.kt",
            "src/a/archived23.py","generated/app.kt","secret-area/data.java")) verify(!p.allows(make(name)))
        verify(!p.allows(other))
        verify(!p.allows(Files.createSymbolicLink(root.resolve("link.kt"), other)))
        verify(p.destination("src/new/created.py") != null)
        for (name in listOf("src/../escape", "/absolute", "C:/absolute","src/temp/test.py","x/.env", "link.kt/test", "src/main/A.kt", "src/.git/data", "dir//a"))
            verify(p.destination(name) == null)
        make("src/.noai")
        verify(p.destination("src/new.py") == null)
        verify(!p.allows(root.resolve("src/main/A.kt")))
        make(".noai")
        verify(!p.allows(make("B.kt")))
    } finally { root.toFile().deleteRecursively(); other.deleteIfExists() }
}

private fun context() {
    val payouts = PackageStyle("Transfer", "java", "package payments;", "public static long[] share(long amount, int[] splits)")
    val journal = """
        package payments;
        public class Journal {
            public record Posting(String name, long amount, int[] splits) {}
            public static long balance(long amount) { return amount; }
        }
    """.trimIndent()
    verify(payouts.example("Journal", journal)?.second?.trim()?.startsWith("public static long balance") == true)
    verify(payouts.example("Journal", journal.replace("amount", "total")) == null)
    val data = PackageStyle("UserDto", "java", "package payments;", "record UserDto(String name)")
    verify(data.example("OrderDto", "package payments;\npublic record OrderDto(String name) {}") != null)
    val account = PackageStyle("signin", "py", "", "def authenticate(email):\n    if not valid(email): return None")
    verify(account.example("cache", "def lookup(key):\n    if not fresh(key): return None") == null)
    verify(account.example("signup", "def verify_email(email):\n    return check(email)") != null)
    val handles = PackageStyle("signup", "py", "", "def valid_handle(name):\n    return len(name) >= 3")
    verify(handles.example("expiry", "def still_valid(now, expires):\n    return now < expires") == null)
    val python = PackageStyle("quantity", "py", "", "group_by_count")
    val pythonPeer = """
        from collections import Counter  # only the binding should be sent
        from os import environ
        import statistics as stats

        def group_by_key(rows):
            # environ.get("EXAMPLE")
            return Counter(rows), stats.mean(rows)
    """.trimIndent()
    val sample = checkNotNull(python.example("summary", pythonPeer)).second
    verify(sample.startsWith("from collections import Counter\nimport statistics as stats\n"))
    verify("from os" !in sample && "only the binding" !in sample)
    verify(sample.lines().size <= 12 && Context.units(sample) <= 240)
    val unresolved = "def counts(rows):\n    return Counter(rows)"
    verify(PythonImports.missing(sample, "", unresolved) == "Counter")
    verify(PythonImports.missing(sample, "", "from collections import Counter\n$unresolved") == null)
    verify(PythonImports.missing(sample, "", "def f(Counter):\n    return Counter()") == null)
    verify(PythonImports.missing(sample, "", "def Counter(): pass\nCounter()") == null)
    verify(PythonImports.missing(sample, "", "counter.Counter([]) # Counter()\ntext = 'Counter()'") == null)
    verify(PythonImports.missing(sample, "", "import statistics as stats\nstats.mean(rows)") == null)
    verify(PythonImports.missing(sample, "", "stats.mean(rows)") == "stats")
    verify(PythonImports.missing(sample, "", "from tools import *\n$unresolved") == null)
    verify(PythonImports.missing(sample, unresolved, unresolved) == null)
    val longBlock = "def values():\n" + "    Counter()\n".repeat(10) + "    return 2"
    verify(PythonImports.include(listOf("from collections import Counter"), 1, longBlock) == longBlock)
    val service = PackageStyle("UserService", "kt", "/* package fake */\npackage orders", "suspend fun saveUser()")
    verify(service.affinity("OrderService") > service.affinity("Repository"))
    verify(service.example("OrderService", "package orders.v2\nfun saveUser() = other()") == null)
    verify(service.example("OrderTest", "package orders\nfun saveUser() = other()") == null)
    val peer = "package orders\nfun status() = 1\n    @Transactional\n    suspend fun saveOrder() {\n        persist()\n    }\n"
    verify(service.example("OrderService", peer)?.second == peer.substringAfter("= 1\n").trimEnd())
    val record = PackageStyle("UserDto", "kt", "package app", "")
    verify(record.example("OrderDto", "package app\ndata class OrderDto(val id: Long)")?.second == "data class OrderDto(val id: Long)")
    val style = StyleExample("app/OrderService.kt", "    fun save() {\n        runCatching { persist() }\n    }")
    val blank = "fun ship() {\n    "
    val styled = Context.build(blank, "\n}", emptyList(), false, style = style)
    verify(styled.prefix.endsWith(blank) && "\n//         runCatching" in styled.prefix && styled.limit == 256)
    val tiny = Context.build(blank, "\n}", emptyList(), false, budget = 48, style = style)
    verify(tiny.prefix == blank)
    verify(codeOnly("'''hello\ncall()\n'''\n# call()\ncall()", "py").lines().map { it.trim() } ==
        listOf("", "", "", "", "call()"))
    verify(codeOnly("val url = \"https://host\"; work() // ignored", "kt").trimEnd().endsWith("work()"))
    fun limit(before: String, after: String = "", python: Boolean = false) =
        Context.build(before, after, emptyList(), python).limit
    verify(limit("return repo.", ";") == 64)
    verify(limit("customer2?.lo") == 64)
    verify(limit("items[0].", python = true) == 64)
    verify(limit("getRepo().load") == 64)
    verify(limit("return ") == 128)
    verify(limit("val price = 3.14") == 128)
    verify(limit("fun sum() {\n    return a + ", "\n}") == 128)
    verify(limit("public int sum(int x, int y) {\n    ", "\n}") == 256)
    verify(limit("fun load() {", "}") == 256)
    verify(limit("async def load(user_id: int) -> str:\n    ", python = true) == 256)
    verify(limit("class IntQueue {\n    ") == 512)
    verify(limit("// 实现队列\n    ") == 512)
    verify(limit("/* Check both fields. */\nfun validate() {\n    ") == 512)
    verify(limit("# 校验邮箱\n    ", python = true) == 512)
    verify(limit("# 校验邮箱\ndef validate(email):\n    ", python = true) == 512)
    verify(limit("# 校验邮箱\n    ", "existing()", python = true) == 128)
    verify(limit("val url = \"https://example.org\"\n") == 128)
    val capped = Context.build("fun sum() {\n    ", "\n}", emptyList(), false, maxTokens = 97)
    val fixed = Context.build("repo.", ";", emptyList(), false, maxTokens = 384, adaptive = false)
    verify(capped.limit == 97 && fixed.limit == 384)
    verify(Context.build("repo.", "", emptyList(), false, maxTokens = 1).limit == 1)
    verify(Context.build("repo.", "", emptyList(), false, maxTokens = 4096, adaptive = false).limit == 4096)
    val deepSeek = Config().target(false)
    val ollama = Profile(Backend.OLLAMA, Backend.OLLAMA.base, "coder").endpoint("fill")
    verify(JsonParser.parseString(Client.payload(deepSeek, null, capped)).asJsonObject["max_tokens"].asInt == 97)
    verify(JsonParser.parseString(Client.payload(ollama, null, fixed)).asJsonObject
        .getAsJsonObject("options")["num_predict"].asInt == 384)
    val cases = listOf(
        Triple("class Screen(val repo: UserRepository) { fun load() = repo.", "data/UserRepository.kt",
            "interface UserRepository {\n fun loadUser(id: Long, source: String): User\n}"),
        Triple("UserRepository repo = new UserRepository();\nrepo.lo", "lib/UserRepository.java",
            "class UserRepository {\n public User loadUser(int id) { return null; }\n public User loadUser(String id) { return null; }\n}"),
        Triple("from data.users import UserRepository as Repo\nrepo = Repo()\nrepo.", "data/users.py",
            "class UserRepository:\n    def loadUser(self, user_id, *, active=True):\n        pass")
    )
    for ((prefix, file, code) in cases) {
        val q = checkNotNull(LanguageHints.query(prefix))
        verify(file.substringAfterLast('/') in q.files)
        val hints = LanguageHints.extract(q, file, code, 80)
        verify(hints.any { it.code.contains("loadUser(") })
        if (file.endsWith("java")) verify(hints.count { it.code.contains("loadUser") } == 2)
        val examples = (1..8).map { Hint("x", "repo.loadUser($it)", true, it) }
        val infill = Context.build("汉".repeat(20000) + prefix, "x".repeat(20000), hints + examples, file.endsWith("py"))
        verify(infill.limit == 64)
        verify(infill.prefix.endsWith(prefix) && infill.prefix.contains("loadUser("))
        verify(Context.units(infill.prefix) + Context.units(infill.suffix) <= 4096)
        verify(infill.prefix.lines().count { it.contains("repo.loadUser(") } == 2)
    }
    val q = checkNotNull(LanguageHints.query("val repo: UserRepository\nrepo."))
    verify(LanguageHints.extract(q, "Utility.kt", "fun UserRepository.fresh() = true", 10).size == 1)
}

private suspend fun network() = coroutineScope {
    val requests = AtomicInteger(0)
    val pool = Executors.newCachedThreadPool()
    val slowStarted = CompletableDeferred<Unit>()
    val release = java.util.concurrent.CountDownLatch(1)
    val revoked = java.util.concurrent.atomic.AtomicBoolean(false)
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.executor = pool
    server.createContext("/") { exchange ->
        exchange.use { x ->
            requests.incrementAndGet()
            if (x.requestMethod == "GET") {
                val code = when (x.requestHeaders.getFirst("Authorization")) {
                    "Bearer slow" -> {
                        slowStarted.complete(Unit)
                        release.await(8, java.util.concurrent.TimeUnit.SECONDS)
                        200
                    }
                    "Bearer fast" -> if (revoked.get()) 403 else 200
                    "Bearer invalid" -> 401
                    "Bearer unsupported" -> 404
                    "Bearer limited" -> 429
                    else -> 200
                }
                val data = when {
                    code == 429 -> """{"error":{"code":"api_key_spend_limit_exceeded","message":"private"}}"""
                    x.requestURI.path == "/api/tags" -> """{"models":[{"name":"coder:latest"}]}"""
                    x.requestHeaders.getFirst("Authorization") == "Bearer empty" -> """{"data":[]}"""
                    else -> """{"data":[{"id":"demo","name":"Demo"},{"id":"demo"}]}"""
                }
                x.sendResponseHeaders(code, 0)
                x.responseBody.write(data.toByteArray())
                return@use
            }
            val json = JsonParser.parseString(x.requestBody.reader().readText()).asJsonObject
            val model = json["model"].asString
            if (model.startsWith("limit-")) {
                val detail = when (model) {
                    "limit-credit" -> """{"type":"insufficient_quota","code":"credit_balance_exhausted","message":"private"}"""
                    "limit-quota" -> """{"type":"insufficient_quota","code":null}"""
                    "limit-project" -> """{"type":"insufficient_quota","code":"project_spend_limit_exceeded"}"""
                    "limit-speed" -> """{"type":"tokens","code":"rate_limit_exceeded"}"""
                    else -> """{"code":{"unknown":"private"},"message":"private"}"""
                }
                if (model == "limit-speed") x.responseHeaders.set("Retry-After", "90")
                x.sendResponseHeaders(429, 0)
                x.responseBody.write("""{"error":$detail}""".toByteArray())
                return@use
            }
            val status = model.toIntOrNull() ?: 200
            if (status == 429) x.responseHeaders.set("Retry-After", "60")
            x.sendResponseHeaders(status, 0)
            if (status != 200) { x.responseBody.write("private token 123".toByteArray()); return@use }
            fun write(line: String) {
                x.responseBody.write((line + "\n").toByteArray()); x.responseBody.flush()
            }
            try {
                when {
                    model == "pause" -> { write("data: {\"choices\":[{\"text\":\"first\"}]}"); Thread.sleep(3000) }
                    model == "partial" -> write("data: {\"choices\":[{\"text\":\"partial\"}]}")
                    model == "broken" -> write("data: {bad")
                    model == "exhausted" -> write("""data: {"choices":[{"delta":{"reasoning_content":"hidden"},"finish_reason":"length"}]}""")
                    x.requestURI.path == "/api/generate" -> write("""{"response":"ok","done":true,"done_reason":"stop"}""")
                    x.requestURI.path == "/api/chat" -> write("""{"message":{"content":"ok"},"done":true}""")
                    x.requestURI.path == "/v1/completions" -> {
                        write(": keepalive")
                        write("""data: {"choices":[{"text":"foo","finish_reason":null}]}""")
                        write("""data: {"choices":[{"text":"()","finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":2}}""")
                        write("data: [DONE]")
                    }
                    else -> {
                        write("""data: {"choices":[{"delta":{"role":"assistant"}}]}""")
                        write("""data: {"choices":[{"delta":{"reasoning_content":"hidden","content":null}}]}""")
                        write("""data: {"choices":[{"delta":{"content":"你"}}]}""")
                        write("""data: {"choices":[{"delta":{"content":"好"},"finish_reason":"stop"}]}""")
                        write("data: [DONE]")
                    }
                }
            } catch (_: InterruptedException) { } catch (_: java.io.IOException) { }
        }
    }
    server.start()
    try {
        val base = "http://127.0.0.1:" + server.address.port
        val e = Endpoint(Backend.COMPATIBLE, base + "/v1", "m", "chat")
        verify(e.copy(model="").modelsUri().path == "/v1/models")
        verify(Config().target(true).modelsUri().toString() == "https://api.deepseek.com/models")
        verify(Catalog.parse("""{"data":[{"id":"deepseek-flash"}]}""",Backend.DEEPSEEK).single().fim == true)
        verify(runCatching { Catalog.parse("""{"data":[{}]}""", Backend.COMPATIBLE) }.isFailure)
        verify(Catalog.list(e, "valid").single() == ModelInfo("demo","Demo"))
        val getCount = requests.get()
        verify(Catalog.list(e,"valid").size == 1 && requests.get() == getCount)
        verify(Catalog.list(e,"valid", true).size == 1 && requests.get() == getCount+1)
        verify(Catalog.requireModel(e.copy(model = "demo"), "valid").id == "demo")
        verify(runCatching { Catalog.requireModel(e, "valid") }.exceptionOrNull()?.message?.contains("重新选择") == true)
        verify(runCatching { Catalog.requireModel(e.copy(model = "demo"), "empty") }.exceptionOrNull() is ServiceProblem)
        verify(Catalog.list(e,"empty").isEmpty())
        verify(Catalog.list(e.copy(backend=Backend.OLLAMA,address=base),"").single().id == "coder:latest")
        for ((key,msg) in listOf("invalid" to "认证","unsupported" to "不支持","limited" to "密钥支出"))
            verify(runCatching { Catalog.list(e,key) }.exceptionOrNull()?.message?.contains(msg) == true)
        val slow = async { Catalog.list(e, "slow", true) }
        withTimeout(4000) { slowStarted.await() }
        val fast = try {
            withTimeoutOrNull(1500) { Catalog.list(e, "fast") }
        } finally {
            release.countDown()
        }
        slow.await()
        verify(fast?.size == 1)
        val before = requests.get()
        verify(Catalog.list(e, "fast").size == 1 && requests.get() == before)
        revoked.set(true)
        for (refresh in listOf(true, false)) {
            val error = runCatching { Catalog.list(e, "fast", refresh) }.exceptionOrNull()
            verify(error is ServiceProblem && error.message.orEmpty().contains("403"))
        }
        val f = Infill("a", "b")
        val turns = listOf(Turn("user", "hello"))
        val parts = mutableListOf<String>()
        val answer = Client.stream(e, "", turns = turns) { parts.add(it) }
        verify(answer.finished && answer.text == "你好" && parts == listOf("你", "好"))
        val empty = runCatching { Client.stream(e.copy(model = "exhausted"), "", turns = turns) }.exceptionOrNull()
        verify(empty is ServiceProblem && empty.message!!.contains("思考深度") && !empty.message!!.contains("hidden"))
        val code = Client.stream(e, "", fill = f)
        verify(code.finished && code.text == "foo()" && code.usage == Usage(10, 2))
        val ollama = e.copy(backend = Backend.OLLAMA, address = base)
        verify(Client.stream(ollama, "", fill = f).text == "ok")
        verify(Client.stream(ollama, "", turns = turns).text == "ok")
        verify(!Client.stream(e.copy(model = "partial"), "", fill = f).finished)
        val received = CompletableDeferred<Unit>()
        val job = launch { Client.stream(e.copy(model = "pause"), "", fill = f) { received.complete(Unit) } }
        withTimeout(2000) { received.await(); job.cancelAndJoin() }
        verify(job.isCancelled)
        val timeout = runCatching { Client.stream(e.copy(model = "pause"), "", fill = f, timeoutMs = 100) }.exceptionOrNull()
        verify(timeout is ServiceProblem)
        suspend fun limited(name: String): String {
            val target = e.copy(model = "limit-$name", credentialId = name)
            val error = runCatching { Client.stream(target, "old", turns = turns) }.exceptionOrNull()
            verify(error is ServiceProblem && "429" in error.message.orEmpty() && "private" !in error.message.orEmpty())
            return error!!.message!!
        }
        val credit = limited("credit")
        verify("余额已耗尽" in credit && "秒后" !in credit)
        val beforeRetry = requests.get()
        verify(limited("credit") == credit && requests.get() == beforeRetry)
        verify(Client.stream(e.copy(credentialId = "credit"), "new", turns = turns).finished)
        verify("额度不足" in limited("quota"))
        verify("项目支出" in limited("project"))
        verify("90 秒" in limited("speed"))
        verify("未说明" in limited("other"))
        for (name in listOf("broken", "400", "401", "402", "404", "422", "503", "429")) {
            val error = runCatching { Client.stream(e.copy(model = name), "", fill = f) }.exceptionOrNull()
            verify(error is ServiceProblem && !error.message.orEmpty().contains("private"))
        }
        val count = requests.get()
        verify(runCatching { Client.stream(e, "", fill = f) }.isFailure && requests.get() == count)
    } finally { server.stop(0); pool.shutdownNow() }
}

private fun editProtocol() {
    val sources = listOf(Editable("F1", "lib.py", "x = 1\ny = 2\nz = 3\n"), Editable("F2", "app.py", "return x"))
    fun parse(s: String) = Edits.parse("""{"edits":[$s]}""", sources)
    val a = """{"id":"F1","before":"x = 1","after":"x = 100"}"""
    val b = """{"id":"F1","before":"z = 3","after":"z = 4"}"""
    val c = """{"id":"F2","before":"return x","after":"return x + 1"}"""
    verify(parse("$b,$c,$a") == mapOf("F1" to "x = 100\ny = 2\nz = 4\n", "F2" to "return x + 1"))
    verify(parse("").isEmpty())
    for (bad in listOf("$a,$a", "$b," + a.replace("F1","../outside"), a.replace("x = 1"," = "),
        a.replace("x = 1",""), a.replace("x = 1","missing"), a.replace("before","path"),
        "$a," + b.replace("z = 3","x ="), a.replace("F1","F3"), "{", """{"id":"F1","before":1,"after":null}""")) {
        verify(runCatching { parse(bad) }.isFailure)
    }
    for (payload in listOf(
        """{"edits":[],"edits":[$a]}""",
        """{"edits":[{"id":"F2","\u0069d":"F1","before":"x = 1","after":"changed"}]}""",
        """{edits:[]}""", """{"edits":[]} {"edits":[]}""",
        "```python\n{\"edits\":[]}\n```",
        """{"edits":[{"id":"F1","before":"x = 1","after":"\uD800"}]}""",
        """{"edits":[]}""" + "/* uneven */", "[".repeat(5000) + "]".repeat(5000)
    )) verify(runCatching { Edits.parse(payload, sources) }.exceptionOrNull() is ServiceProblem)
    verify(Edits.parse("```JSON\n{\"edits\":[$a]}\n```", sources) == parse(a))
    verify(runCatching { Edits.parse("{}", sources) }.isFailure)
    verify(runCatching { Edits.parse("unexpected response", sources) }.isFailure)
    verify(parse(a.replace("x = 100", ""))["F1"] == "\ny = 2\nz = 3\n")
    verify(parse(a.replace("x = 100","x = 1")).isEmpty())
    verify(Edits.parse("""{"edits":[{"id":"F1","before":"","after":"new"}]}""",
        listOf(Editable("F1","a","")))["F1"] == "new")
    verify(render("abcd", listOf(Part(3,4,"x"), Part(0,1,"yz"))) == "yzbcx")
    verify(runCatching { Edits.parse("""{"edits":[$b]}""", sources, mapOf("F1" to listOf(0..4))) }.isFailure)
}

private fun transcript() {
    val markdown = """
        ## `training.py` 逐行详解

        > **说明**：引用由编辑器提供。

        ---

        1. **`softmax`** 用于归一化。
        2. 参见 [实现](src/model.py:12)。

        ```python
        if x > 0:
            print("---")
        ```
    """.trimIndent()
    val plainLine = parseReply("参见 data/users.py:1").single() as ReplyBlock.Prose
    verify(plainLine.spans.single().text == "参见 data/users.py:1")
    val blocks = parseReply(markdown)
    val text = blocks.filterIsInstance<ReplyBlock.Prose>()
    verify(text.first().heading > 0 && text.first().spans.first().code)
    verify(text[1].quote && text[1].spans.first().text == "说明")
    verify(blocks[2] == ReplyBlock.Divider)
    verify(text[2].marker == "1." && text[2].spans.first() == Span("softmax",bold=true,code=true))
    verify(text[3].spans.any { it.link == "src/model.py:12" && it.text == "实现" })
    val code = blocks.last() as ReplyBlock.Code
    verify(code.language == "python" && code.text == "if x > 0:\n    print(\"---\")")
    verify(parseReply(markdown.dropLast(1), streaming = true).last() == code)
    verify(parseReply("```python\nprint(1)", streaming = true).single() == ReplyBlock.Code("python", "print(1)"))
    verify(parseReply("x > 0 和 `---`").filterIsInstance<ReplyBlock.Prose>().single().spans.joinToString("") { it.text } == "x > 0 和 ---")
    val pending = parseReply("**说明**：调用 `soft_max", streaming = true).single() as ReplyBlock.Prose
    verify(pending.spans.last().code && pending.spans.last().text == "soft_max")
    val strong = parseReply("**还没结束", streaming = true).single() as ReplyBlock.Prose
    verify(strong.spans.single() == Span("还没结束", bold = true))
    val table = "| 行 | 说明 |\n|---|---|\n| `import x` | **加载** 模块 |\n| 第二行 | 解释"
    val rows = parseReply(table, streaming = true).filterIsInstance<ReplyBlock.TableRow>()
    verify(rows.size == 3 && rows.first().header && rows.first().cells[1].single() == Span("说明", bold = true))
    verify(rows[1].cells[0].single() == Span("import x", code = true) && rows[1].cells[1].first().bold)
    verify(rows.last().cells.last().single().text == "解释")
    verify(parseReply("| 行 | 说明 |\n|---|", streaming = true).isEmpty())
    verify(parseReply("```python\nprint('|---|---|')\n```").single() is ReplyBlock.Code)
    val joined = "第一行\n.numpy() 有限制条件。\n$table\n本例"
    for (stream in listOf(false, true)) {
        val parts = mutableListOf<String>()
        val parsed = parseReply(joined, stream) { a, b, _ -> parts += joined.substring(a, b) }
        verify(parts == listOf(table) && parsed.filterIsInstance<ReplyBlock.TableRow>() == rows)
        verify(parsed.size == 5 && (parsed.last() as ReplyBlock.Prose).spans.single().text == "本例")
    }
    val twice = "开头\n$table\n中间\n$table\n结尾"
    val offsets = mutableListOf<Int>()
    parseReply(twice) { a, _, _ -> offsets += a }
    verify(offsets == listOf(twice.indexOf(table), twice.lastIndexOf(table)))
    verify(parseReply("```text\n$joined\n```").single() == ReplyBlock.Code("text", joined))
    for (i in table.indices) parseReply(table.take(i), streaming = true)
    for (i in markdown.indices) parseReply(markdown.take(i), streaming = true)
}

fun main() = runBlocking {
    transcript()
    inlineChecks(::verify)
    predictionChecks(::verify)
    editProtocol()
    model()
    imageRequests()
    reasoning()
    responsesChecks(::verify)
    guards()
    executionChecks(::verify)
    moduleVerificationChecks(::verify)
    workflowChecks(::verify)
    context()
    retrievalChecks(::verify)
    network()
    mcpClientChecks(::verify)
    externalRequestChecks(::verify)
    historyPressure(::verify)
    usageChecks(::verify)
    providerChecks(::verify)
    deepSeekToolChecks(::verify)
    directEvidenceChecks(::verify)
    taskControlChecks(::verify)
    billingChecks(::verify)
    agentChecks(::verify)
    capabilityChecks(::verify)
    kotlinTemplateChecks(::verify)
    pythonTemplateChecks(::verify)
    routingChecks(::verify)
    println("PASS: $assertions checks (Markdown, configuration, edits, policy, project context, loopback transports)")
}
