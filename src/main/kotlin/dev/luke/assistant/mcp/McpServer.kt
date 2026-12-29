package dev.luke.assistant

import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

class McpConnection internal constructor(val url: String, val token: String)

@Service(Service.Level.PROJECT)
class McpServer(private val project: Project) : Disposable {
    private val slots = Semaphore(4)
    private var server: HttpServer? = null
    @Volatile var connection: McpConnection? = null
        private set

    private fun enabled() = !project.isDisposed && !project.isDefault && project.policy().enabled &&
        settings().canSendCode() && TrustedProjects.isProjectTrusted(project) &&
        project.basePath?.let { Files.notExists(Path.of(it, ".noai"), LinkOption.NOFOLLOW_LINKS) } == true

    @Synchronized fun start(): McpConnection {
        if (!enabled()) throw ServiceProblem("请先信任此本地项目、检查 .noai 和项目隐私设置，并在 CodeTwill 设置中授权。")
        connection?.let { return it }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 8)
        val info = McpConnection("http://127.0.0.1:" + http.address.port + "/mcp", token)
        http.executor = Executors.newVirtualThreadPerTaskExecutor()
        http.createContext("/mcp") { exchange ->
            exchange.use {
                if (!slots.tryAcquire()) return@use it.reply(429)
                try {
                    it.handle(info)
                } catch (_: IOException) {
                    // A client can disconnect while a search is finishing.
                } catch (_: Exception) {
                    if (it.responseCode < 0) it.reply(500)
                } finally {
                    slots.release()
                }
            }
        }
        http.start()
        server = http
        connection = info
        return info
    }

    @Synchronized fun stop() {
        connection = null
        server?.let {
            it.stop(0)
            (it.executor as java.util.concurrent.ExecutorService).shutdownNow()
        }
        server = null
    }

    override fun dispose() = stop()

    private fun HttpExchange.reply(status: Int, message: Any? = null) {
        responseHeaders.set("Cache-Control", "no-store")
        if (message == null) return sendResponseHeaders(status, -1)
        val bytes = McpProtocol.json.toJson(message).encodeToByteArray()
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun HttpExchange.handle(info: McpConnection) {
        val host = "127.0.0.1:" + localAddress.port
        val headers = requestHeaders
        if (headers["Host"] != listOf(host) || headers["Origin"]?.let { it != listOf("http://$host") } == true)
            return reply(403)
        if (requestURI.toString() != "/mcp") return reply(404)
        val auth = headers["Authorization"]?.singleOrNull().orEmpty()
        if (!MessageDigest.isEqual(auth.encodeToByteArray(), "Bearer ${info.token}".encodeToByteArray())) {
            responseHeaders.set("WWW-Authenticate", "Bearer")
            return reply(401)
        }
        if (requestMethod != "POST") {
            responseHeaders.set("Allow", "POST")
            return reply(405)
        }
        if (headers["Content-Type"]?.singleOrNull()?.substringBefore(';')?.trim()?.lowercase() != "application/json")
            return reply(415)
        if (headers["MCP-Protocol-Version"]?.let { it.singleOrNull() !in McpProtocol.versions } == true) return reply(400)
        if (connection !== info || !enabled()) return reply(403)
        val bytes = requestBody.readNBytes(16385)
        if (bytes.size > 16384) return reply(413)
        val raw = try {
            McpProtocol.json.fromJson(bytes.decodeToString(throwOnInvalidSequence = true), JsonElement::class.java)
        } catch (_: CharacterCodingException) {
            null
        } catch (_: JsonParseException) {
            null
        } ?: return reply(400, McpProtocol.error(null, -32700, "Parse error"))
        val policy = project.policy().copy()
        val response = runBlocking { McpProtocol.respond(project, policy, raw) }
        if (connection !== info || !enabled() || policy != project.policy()) return reply(403)
        if (response == null) reply(202) else reply(200, response)
    }
}
