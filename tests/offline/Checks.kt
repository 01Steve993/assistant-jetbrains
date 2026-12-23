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
    fun count(files: List<String>, server: Endpoint = e) = Messages.plan(listOf(old), server, files, "?", emptyList(), "test", false).size
    verify(count(listOf("src/A.kt")) == 4)
    verify(count(emptyList()) == 2)
    verify(count(listOf("src/A.kt"), local) == 2)
    verify(Messages.plan(listOf(old), e, listOf("src/A.kt"), "?", emptyList(), "test", true).size == 2)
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
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.executor = pool
    server.createContext("/") { exchange ->
        exchange.use { x ->
            requests.incrementAndGet()
            if (x.requestMethod == "GET") {
                val code = when (x.requestHeaders.getFirst("Authorization")) {
                    "Bearer invalid" -> 401
                    "Bearer unsupported" -> 404
                    else -> 200
                }
                val data = when {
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
        verify(Catalog.list(e,"empty").isEmpty())
        verify(Catalog.list(e.copy(backend=Backend.OLLAMA,address=base),"").single().id == "coder:latest")
        for ((key,msg) in listOf("invalid" to "认证","unsupported" to "不支持"))
            verify(runCatching { Catalog.list(e,key) }.exceptionOrNull()?.message?.contains(msg) == true)
        val f = Infill("a", "b")
        val turns = listOf(Turn("user", "hello"))
        val parts = mutableListOf<String>()
        val answer = Client.stream(e, "", turns = turns) { parts.add(it) }
        verify(answer.finished && answer.text == "你好" && parts == listOf("你", "好"))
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
    for (i in table.indices) parseReply(table.take(i), streaming = true)
    for (i in markdown.indices) parseReply(markdown.take(i), streaming = true)
}

fun main() = runBlocking {
    transcript()
    editProtocol()
    model()
    guards()
    context()
    network()
    println("PASS: $assertions checks (Markdown, configuration, edits, policy, project context, loopback transports)")
}
