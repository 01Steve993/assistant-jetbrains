package dev.luke.assistant

import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal suspend fun mcpClientChecks(verify: (Boolean) -> Unit) = coroutineScope {
    val token = "private-test-value"
    val allowed = AtomicBoolean(false)
    suspend fun refused(action: suspend () -> Any) {
        val error = runCatching { action() }.exceptionOrNull()
        verify(error is ServiceProblem && token !in error.message.orEmpty() && "untrusted-error" !in error.message.orEmpty())
    }
    for (url in listOf("http://localhost:9000/mcp", "https://example.org:8443/mcp", "http://127.1:9000/mcp",
        "http://127.0.0.1/mcp", "http://127.0.0.1:0", "http://127.0.0.1:65536", "http://[::ffff:127.0.0.1]:9000",
        "http://[::1%25lo]:9000", "http://user:pw@127.0.0.1:8000", "http://127.0.0.1:9000/mcp?$token",
        "http://127.0.0.1:9000/mcp#fragment", "http://127.0.0.1:9000/../admin", "http://127.0.0.1:9000/%2fadmin",
        "http://127.0.0.1:9000//example.org", "file:///mcp", "http://127.0.0.1:9000/mcp\n")) {
        refused { validateMcpAddress(url) }
    }
    verify(validateMcpAddress("https://[::1]:8443/tools/mcp").host == "[::1]")
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val executor = Executors.newVirtualThreadPerTaskExecutor()
    val url = "http://127.0.0.1:${server.address.port}/mcp"
    val requests = CopyOnWriteArrayList<String>()
    val errors = CopyOnWriteArrayList<String>()
    val mode = AtomicReference("normal")
    val started = CompletableDeferred<Unit>()
    val listing = CompletableDeferred<Unit>()
    val sendList = CountDownLatch(1)
    val release = CountDownLatch(1)
    val schema = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"],"additionalProperties":false}"""
    val tool = """{"name":"search.echo","description":"Echo query","inputSchema":$schema}"""
    server.executor = executor
    server.createContext("/") { exchange ->
        exchange.use { x ->
            val state = mode.get()
            if (x.requestURI.path != "/mcp") {
                errors.add("followed redirect")
                x.sendResponseHeaders(403, -1)
                return@use
            }
            val body = x.requestBody.readBytes().decodeToString()
            val request = strictPacket(body)!!.asJsonObject
            val method = request.get("method").asString
            val id = request.get("id")
            val headers = x.requestHeaders
            requests.add(method)
            fun expect(test: Boolean, label: String) {
                if (!test) errors.add("$state/$method/$label")
            }
            expect(x.requestMethod == "POST" && request["jsonrpc"].asString == "2.0", "POST")
            expect(headers.getFirst("Content-Type").startsWith("application/json") &&
                headers.getFirst("Accept").contains("text/event-stream") && headers.getFirst("Accept").contains("application/json"), "MIME")
            expect(token !in body && headers.getFirst("Authorization") == if (state == "anonymous") null else "Bearer $token", "token")
            if (method == "initialize") {
                expect(headers.getFirst("MCP-Session-Id") == null, "fresh session")
                expect(request["params"].asJsonObject["capabilities"].asJsonObject.size() == 0, "no client features")
                if (state != "anonymous") x.responseHeaders.set("MCP-Session-Id", if (state == "bad-session") "bad id" else "session-a")
            } else {
                expect(headers.getFirst("MCP-Protocol-Version") == "2025-11-25", "version")
                expect(headers.getFirst("MCP-Session-Id") == if (state == "anonymous") null else "session-a", "session header")
            }
            if (method == "notifications/initialized") {
                expect(id == null, "notification id")
                x.sendResponseHeaders(if (state == "bad-notification") 200 else 202, -1)
                return@use
            }
            expect(id != null, "request id")
            if (state == "redirect") {
                x.responseHeaders.set("Location", "/forbidden")
                x.sendResponseHeaders(307, -1)
                return@use
            }
            if (state == "auth-error") {
                x.sendResponseHeaders(401, -1)
                return@use
            }
            if (state == "stall") {
                x.responseHeaders.set("Content-Type", "text/event-stream")
                x.sendResponseHeaders(200, 0)
                x.responseBody.write(": comment\n\n".toByteArray())
                x.responseBody.flush()
                started.complete(Unit)
                release.await(8, TimeUnit.SECONDS)
                return@use
            }
            val result = when (method) {
                "initialize" -> {
                    if (state == "revoke-init") allowed.set(false)
                    val version = if (state == "mismatch") "unknown" else "2025-11-25"
                    val caps = if (state == "no-tools") "{}" else """{"tools":{}}"""
                    """{"protocolVersion":"$version","capabilities":$caps,"serverInfo":{"name":"local","version":"1"}}"""
                }
                "tools/list" -> {
                    if (state == "revoke-list") allowed.set(false)
                    if (state == "pause-list") {
                        listing.complete(Unit)
                        sendList.await(8, TimeUnit.SECONDS)
                    }
                    if (state == "swap-session") x.responseHeaders.set("MCP-Session-Id", "session-b")
                    val cursor = request.get("params")?.asJsonObject?.get("cursor")?.asString
                    when (state) {
                        "empty" -> """{"tools":[]}"""
                        "description" -> """{"tools":[${tool.replace("Echo query", "New purpose")}]}"""
                        "schema" -> """{"tools":[${tool.replace("string", "integer")}]}"""
                        "duplicate" -> """{"tools":[$tool,$tool]}"""
                        "unsafe" -> """{"tools":[${tool.replace("search.echo", "<html>")}]}"""
                        "bad-schema" -> """{"tools":[${tool.replace(schema, "null")}]}"""
                        "bad-properties" -> """{"tools":[${tool.replace(schema, """{"type":"object","properties":[]}""")}]}"""
                        "bad-required" -> """{"tools":[${tool.replace(schema, """{"type":"object","required":[true]}""")}]}"""
                        "bad-task" -> """{"tools":[${tool.dropLast(1)},"execution":{"taskSupport":"required"}}]}"""
                        "format" -> """{"tools":[${tool.replace("Echo query", "unsafe\u202Ename")}]}"""
                        "secret-meta" -> """{"tools":[${tool.replace("Echo query", token)}]}"""
                        "pages" -> if (cursor == null) """{"tools":[],"nextCursor":"next"}""" else {
                            expect(cursor == "next", "cursor")
                            """{"tools":[$tool]}"""
                        }
                        "loop" -> """{"tools":[],"nextCursor":"again"}"""
                        else -> """{"tools":[$tool]}"""
                    }
                }
                "tools/call" -> {
                    val params = request["params"].asJsonObject
                    expect(params.keySet() == setOf("name", "arguments") && params["name"].asString == "search.echo", "approved tool")
                    expect(params["arguments"].toString() == """{"query":"hello"}""", "approved arguments")
                    if (state == "revoke-result") allowed.set(false)
                    when (state) {
                        "tool-error" -> """{"content":[{"type":"text","text":"untrusted-error $token"}],"isError":true}"""
                        "secret" -> """{"content":[{"type":"text","text":"$token"}]}"""
                        "non-text" -> """{"content":[{"type":"resource_link","uri":"file:///private"}]}"""
                        "bad-result" -> """{"content":[{"type":"text","text":1}]}"""
                        else -> """{"content":[{"type":"text","text":"first"},{"type":"text","text":"second"}],"isError":false}"""
                    }
                }
                else -> error("Unsupported method")
            }
            val normal = """{"jsonrpc":"2.0","id":$id,"result":$result}"""
            val rpc = when (state) {
                "wrong-id" -> """{"jsonrpc":"2.0","id":"wrong","result":$result}"""
                "duplicate-key" -> """{"jsonrpc":"2.0","id":$id,"id":$id,"result":$result}"""
                "rpc-error" -> """{"jsonrpc":"2.0","id":$id,"error":{"code":-32602,"message":"untrusted-error $token"}}"""
                "oversize" -> " ".repeat(600_000) + normal
                "hold" -> "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{}}\n\ndata: $normal\n\n"
                "sse" -> ": keepalive\r\nid: 1\r\ndata:\r\n\r\nevent: message\r\ndata: ${normal.substringBefore("\"result\"")}\r\ndata: \"result\":$result}\r\n\r\n"
                "server-request" -> "data: {\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"roots/list\"}\n\ndata: $normal\n\n"
                "truncated" -> "data: $normal\n"
                else -> normal
            }
            val mime = when (state) {
                "sse", "hold", "server-request", "truncated" -> "text/event-stream; charset=utf-8"
                "wrong-type" -> "text/plain"
                else -> "application/json"
            }
            val bytes = if (state == "invalid-utf8") byteArrayOf(0xc0.toByte(), 0x80.toByte()) else rpc.toByteArray()
            x.responseHeaders.set("Content-Type", mime)
            val hold = state == "hold" && method == "tools/list"
            x.sendResponseHeaders(200, if (hold) 0L else bytes.size.toLong())
            x.responseBody.write(bytes)
            if (hold) {
                x.responseBody.flush()
                release.await(8, TimeUnit.SECONDS)
            }
        }
    }
    server.start()
    try {
        val client = McpClient(url, token, allowed::get)
        val args = JsonObject().apply { addProperty("query", "hello") }
        verify(requests.isEmpty())
        refused { client.tools() }
        refused { McpClient(url, "bad\r\nheader") { true } }
        verify(requests.isEmpty())
        allowed.set(true)
        val approved = client.tools().single()
        verify(approved.name == "search.echo" && approved.description == "Echo query" && approved.schema.toString() == schema)
        val handshake = listOf("initialize", "notifications/initialized", "tools/list")
        verify(requests == handshake)
        for (case in listOf("normal", "sse", "pages")) {
            requests.clear()
            mode.set(case)
            verify(client.call(approved, args) == "first\nsecond")
            verify(requests == handshake + (if (case == "pages") listOf("tools/list") else emptyList()) + "tools/call")
        }
        mode.set("hold")
        verify(withTimeout(2000) { client.tools() } == listOf(approved))
        mode.set("pause-list")
        val editable = args.deepCopy()
        val pending = async { client.call(approved, editable) }
        withTimeout(3000) { listing.await() }
        editable.addProperty("query", "changed")
        sendList.countDown()
        verify(pending.await() == "first\nsecond")
        mode.set("anonymous")
        verify(McpClient(url, "", allowed::get).tools() == listOf(approved))
        mode.set("empty")
        verify(client.tools().isEmpty())
        for (case in listOf("empty", "description", "schema", "duplicate", "unsafe", "bad-schema", "secret-meta",
            "bad-properties", "bad-required", "bad-task", "format",
            "revoke-init", "revoke-list", "bad-session", "swap-session", "mismatch", "no-tools", "bad-notification", "redirect",
            "auth-error", "wrong-id", "duplicate-key", "rpc-error", "server-request", "truncated", "oversize", "wrong-type",
            "invalid-utf8", "loop")) {
            mode.set(case)
            allowed.set(true)
            requests.clear()
            refused { client.call(approved, args) }
            verify("tools/call" !in requests && requests.count { it == "initialize" } == 1)
        }
        for (case in listOf("bad-properties", "bad-required", "bad-task", "format")) {
            mode.set(case)
            refused { client.tools() }
        }
        for (case in listOf("revoke-result", "tool-error", "secret", "non-text", "bad-result")) {
            mode.set(case)
            allowed.set(true)
            requests.clear()
            refused { client.call(approved, args) }
            verify(requests == handshake + "tools/call")
        }
        mode.set("normal")
        requests.clear()
        refused { client.call(approved.copy(name = "unlisted"), args) }
        refused { client.call(approved, JsonObject()) }
        refused { client.call(approved, JsonObject().apply { addProperty("query", false) }) }
        refused { client.call(approved, JsonObject().apply { addProperty("query", token) }) }
        refused { client.call(approved, args.deepCopy().apply { addProperty("extra", "argument") }) }
        refused { client.call(approved, JsonObject().apply { addProperty("query", "x".repeat(100_000)) }) }
        verify("tools/call" !in requests)
        mode.set("stall")
        val waiting = launch { client.tools() }
        withTimeout(3000) { started.await() }
        withTimeout(2000) { waiting.cancelAndJoin() }
        verify(waiting.isCancelled)
        verify(errors.isEmpty())
    } finally {
        sendList.countDown()
        release.countDown()
        server.stop(0)
        executor.shutdownNow()
    }
}
