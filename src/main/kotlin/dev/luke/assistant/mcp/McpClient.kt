package dev.luke.assistant

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.*
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URI
import java.net.URISyntaxException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration

internal data class ExternalTool(val name: String, val description: String, val schema: JsonObject)

internal fun validateMcpAddress(address: String): URI {
    fun invalid(): Nothing = throw ServiceProblem("请输入带端口的本机 MCP 地址，仅支持 127.0.0.1 或 [::1]，不含凭据、参数或片段。")
    if (address.length !in 1..512) invalid()
    val uri = try { URI(address) } catch (_: URISyntaxException) { invalid() }
    if (uri.scheme !in setOf("http", "https") || uri.host !in setOf("127.0.0.1", "[::1]") ||
        uri.port !in 1..65535 || uri.rawAuthority != "${uri.host}:${uri.port}" ||
        uri.rawQuery != null || uri.rawFragment != null || uri.rawPath.split('/').any { it == "." || it == ".." } ||
        !uri.rawPath.matches(Regex("""(?:/[\w.~\-]+)*/?"""))) invalid()
    return uri
}

private fun invalidMcp(): Nothing = throw ServiceProblem("本机 MCP 服务响应格式无效，或要求不支持的交互。")
private fun JsonElement?.obj() = this?.takeIf { it.isJsonObject }?.asJsonObject ?: invalidMcp()
private fun JsonElement?.text() = this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: invalidMcp()
private fun JsonElement?.flag() = this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: invalidMcp()

/** A user-initiated operation gets one fresh session. Never follow a redirect, request a root,
 * sample a model, reconnect a stream or replay a tool invocation. */
internal class McpClient(val address: String, private val token: String, private val authorized: () -> Boolean) {
    private val endpoint = validateMcpAddress(address)

    init {
        if (token.isNotEmpty() && (token.length > 4096 || !token.matches(Regex("""[A-Za-z0-9._~+/\-]+=*"""))))
            throw ServiceProblem("MCP Bearer 凭据格式无效，请单独填写令牌。")
    }

    suspend fun tools(): List<ExternalTool> = session { list() }

    suspend fun call(approved: ExternalTool, arguments: JsonObject): String {
        // Freeze exactly what was approved before suspending for a new handshake and listing.
        val schema = approved.schema.toString()
        val args = arguments.deepCopy()
        safe(args.toString(), 16_384)
        return session {
            val current = list().singleOrNull { it.name == approved.name }
            if (current == null || current.description != approved.description || current.schema.toString() != schema)
                throw ServiceProblem("MCP 工具或参数定义已变化，请刷新并重新确认。")
            checkArguments(args, current.schema)
            val result = request("tools/call", mapOf("name" to current.name, "arguments" to args))
            if (result.has("isError") && result["isError"].flag())
                throw ServiceProblem("本机 MCP 工具执行失败，未采用返回内容。")
            val blocks = result["content"]?.takeIf { it.isJsonArray }?.asJsonArray ?: invalidMcp()
            val text = if (blocks.isEmpty && result.has("structuredContent"))
                result["structuredContent"].obj().toString()
            else blocks.joinToString("\n") {
                val item = it.obj()
                if (item["type"].text() != "text") throw ServiceProblem("MCP 工具返回了非文本内容，未采用结果。")
                item["text"].text()
            }
            safe(text, 65_536)
        }
    }

    private fun safe(text: String, limit: Int): String {
        val credential = token.isNotEmpty() && (token == text || "Bearer $token" in text ||
            "\"$token\"" in text || token.length >= 8 && token in text)
        if (text.length > limit || credential ||
            text.any { it.isISOControl() && it !in "\n\r\t" || Character.getType(it) == Character.FORMAT.toInt() })
            throw ServiceProblem("MCP 内容超出限制、包含凭据或含不安全字符。")
        return text
    }

    private suspend fun <T : Any> session(block: Session.() -> T): T = withTimeoutOrNull(30_000L) {
        val context = currentCoroutineContext()
        fun allowed() {
            context.ensureActive()
            if (!authorized()) throw ServiceProblem("MCP 访问授权已失效。")
        }
        runInterruptible(Dispatchers.IO) {
            allowed()
            val http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3)).build()
            try {
                val session = Session(http, ::allowed)
                session.initialize()
                session.block().also { allowed() }
            } catch (_: HttpTimeoutException) {
                throw ServiceProblem("本机 MCP 服务响应超时。")
            } catch (_: IOException) {
                context.ensureActive()
                throw ServiceProblem("本机 MCP 连接失败、响应过大或传输中断。")
            } finally {
                http.shutdownNow()
            }
        }
    } ?: throw ServiceProblem("本机 MCP 操作超时。")

    private inner class Session(private val http: HttpClient, private val allowed: () -> Unit) {
        private var next = 1
        private var version: String? = null
        private var sessionId: String? = null

        fun initialize() {
            val response = request("initialize", mapOf("protocolVersion" to McpProtocol.versions.first(),
                "capabilities" to JsonObject(), "clientInfo" to mapOf("name" to "codetwill", "version" to "1.1.0")))
            version = response["protocolVersion"].text().takeIf { it in McpProtocol.versions }
                ?: throw ServiceProblem("本机 MCP 服务使用了不支持的协议版本。")
            val info = response["serverInfo"].obj()
            if (info["name"].text().isBlank() || info["version"].text().isBlank()) invalidMcp()
            if (response["capabilities"].obj()["tools"]?.isJsonObject != true)
                throw ServiceProblem("本机 MCP 服务未声明工具能力。")
            request("notifications/initialized", emptyMap())
        }

        fun list(): List<ExternalTool> {
            val tools = linkedMapOf<String, ExternalTool>()
            val cursors = hashSetOf<String>()
            var cursor: String? = null
            do {
                val result = request("tools/list", cursor?.let { mapOf("cursor" to it) }.orEmpty())
                val items = result["tools"]?.takeIf { it.isJsonArray }?.asJsonArray ?: invalidMcp()
                for (item in items) {
                    val tool = item.obj()
                    val name = safe(tool["name"].text(), 128)
                    if (!name.matches(Regex("""[\w.-]{1,128}""")) || name in tools || tools.size >= 128) invalidMcp()
                    val description = if (tool.has("description")) safe(tool["description"].text(), 2048) else ""
                    val schema = tool["inputSchema"].obj()
                    val support = tool["execution"]?.obj()?.get("taskSupport")?.text()
                    if (schema["type"].text() != "object" || support !in listOf(null, "optional", "forbidden")) invalidMcp()
                    safe(schema.toString(), 16_384)
                    if (schema.has("properties")) {
                        for ((key, field) in schema["properties"].obj().entrySet()) {
                            safe(key, 256)
                            if (!field.isJsonObject) invalidMcp()
                        }
                    }
                    if (schema.has("required")) {
                        val required = schema["required"].takeIf { it.isJsonArray }?.asJsonArray ?: invalidMcp()
                        val names = required.map { it.text() }
                        if (names.size != names.distinct().size) invalidMcp()
                    }
                    tools[name] = ExternalTool(name, description, schema)
                }
                cursor = result["nextCursor"]?.text()?.let { safe(it, 1024) }
                if (cursor != null && (cursor.isEmpty() || !cursors.add(cursor) || cursors.size >= 8))
                    throw ServiceProblem("MCP 工具清单过大或分页游标无效。")
            } while (cursor != null)
            return tools.values.toList()
        }

        fun request(method: String, params: Map<String, Any>): JsonObject {
            val notification = method == "notifications/initialized"
            val id = if (notification) null else next++
            val rpc = linkedMapOf<String, Any>("jsonrpc" to "2.0", "method" to method)
            if (id != null) rpc["id"] = id
            if (params.isNotEmpty()) rpc["params"] = params
            val bytes = McpProtocol.json.toJson(rpc).encodeToByteArray()
            if (bytes.size > 16_384) throw ServiceProblem("MCP 请求超过 16 KiB，未发送。")
            val post = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .apply {
                    if (token.isNotEmpty()) header("Authorization", "Bearer $token")
                    version?.let { header("MCP-Protocol-Version", it) }
                    sessionId?.let { header("MCP-Session-Id", it) }
                }.POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build()
            allowed()
            val response = http.send(post, HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofInputStream(), 262_144))
            return response.body().use { input ->
                allowed()
                val status = response.statusCode()
                if (status != if (notification) 202 else 200)
                    throw ServiceProblem("本机 MCP 服务拒绝请求或响应异常（HTTP $status）。")
                val ids = response.headers().allValues("MCP-Session-Id")
                if (ids.isNotEmpty()) {
                    val sid = ids.singleOrNull() ?: invalidMcp()
                    if (sid.length !in 1..256 || sid.any { it.code !in 0x21..0x7e } ||
                        method != "initialize" && sid != sessionId) invalidMcp()
                    sessionId = sid
                }
                if (notification) {
                    if (input.read() != -1) invalidMcp()
                    allowed()
                    return@use JsonObject()
                }
                val type = response.headers().allValues("Content-Type").singleOrNull()?.substringBefore(';')?.trim()?.lowercase()
                val packet = when (type) {
                    "application/json" -> strictPacket(input.readAllBytes().decodeToString(throwOnInvalidSequence = true)).obj()
                    "text/event-stream" -> readMcpEvent(input, allowed)
                    else -> invalidMcp()
                }
                allowed()
                val received = packet["id"]
                if (packet["jsonrpc"].text() != "2.0" || received?.isJsonPrimitive != true ||
                    !received.asJsonPrimitive.isNumber || received.asString != id.toString()) invalidMcp()
                if (packet.has("error")) throw ServiceProblem("本机 MCP 服务返回了协议错误。")
                if (packet.keySet() != setOf("jsonrpc", "id", "result")) invalidMcp()
                packet["result"].obj()
            }
        }
    }
}

private fun readMcpEvent(input: InputStream, allowed: () -> Unit): JsonObject {
    val reader = InputStreamReader(input, Charsets.UTF_8.newDecoder()).buffered()
    val data = StringBuilder()
    while (true) {
        val line = reader.readLine() ?: invalidMcp()
        if (line.isEmpty()) {
            if (data.isBlank()) {
                data.clear()
                continue
            }
            allowed()
            val packet = strictPacket(data.toString()).obj()
            if (!packet.has("method")) return packet
            if (packet["jsonrpc"].text() != "2.0" || packet.has("id") || packet.has("result") || packet.has("error") ||
                packet["method"].text() !in setOf("notifications/progress", "notifications/message")) invalidMcp()
            data.clear()
            continue
        }
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (line.substringBefore(':')) {
            "data" -> data.append(value).append('\n')
            "event" -> if (value.isNotEmpty() && value != "message") invalidMcp()
            "", "id", "retry" -> Unit
            else -> invalidMcp()
        }
    }
}

private fun checkArguments(args: JsonObject, schema: JsonObject) {
    fun invalid(): Nothing = throw ServiceProblem("MCP 参数与已确认的工具定义不符，未调用工具。")
    val fields = schema["properties"]?.obj() ?: JsonObject()
    if (schema.has("required")) {
        val required = schema["required"].takeIf { it.isJsonArray }?.asJsonArray ?: invalidMcp()
        if (required.any { !args.has(it.text()) }) invalid()
    }
    for ((name, value) in args.entrySet()) {
        if (!fields.has(name)) {
            if (schema.has("additionalProperties") && !schema["additionalProperties"].flag()) invalid()
            continue
        }
        val field = fields[name].obj()
        val primitive = value.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
        when (field["type"]?.text()) {
            "string" -> if (primitive?.isString != true) invalid()
            "boolean" -> if (primitive?.isBoolean != true) invalid()
            "number" -> if (primitive?.isNumber != true) invalid()
            "integer" -> if (primitive?.isNumber != true || primitive.asString.toLongOrNull() == null) invalid()
            "array" -> if (!value.isJsonArray) invalid()
            "object" -> if (!value.isJsonObject) invalid() else checkArguments(value.asJsonObject, field)
            "null" -> if (!value.isJsonNull) invalid()
            null -> Unit
            else -> invalidMcp()
        }
    }
}
