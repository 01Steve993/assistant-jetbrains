package dev.luke.assistant

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import java.io.InputStream
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ServiceProblem(message: String) : Exception(message)
data class Reply(val text: String, val finished: Boolean, val usage: Usage?)

object Client {
    internal val http by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build() }
    private val gson = Gson()
    private val cooldowns = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun throttle(e: Endpoint, header: String) {
        val now = System.currentTimeMillis()
        val seconds = header.toLongOrNull() ?: runCatching {
            val retry = java.time.ZonedDateTime.parse(header, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
            (retry.toInstant().toEpochMilli() - now) / 1000 + 1
        }.getOrDefault(30)
        cooldowns[e.keyId] = now + 1000 * seconds.coerceIn(1, 86400)
    }

    fun payload(e: Endpoint, turns: List<Turn>?, fill: Infill?): String {
        require((turns == null) != (fill == null))
        val params = linkedMapOf<String, Any>("model" to e.model, "stream" to true)
        val ollama = e.backend == Backend.OLLAMA
        if (turns != null) {
            params["messages"] = turns
            if (e.backend == Backend.DEEPSEEK) params["thinking"] = mapOf("type" to "disabled")
            if (!ollama) params["max_tokens"] = 4096
        } else if (fill != null) {
            params["prompt"] = fill.prefix
            params["suffix"] = fill.suffix
            if (ollama) params["options"] = mapOf("num_predict" to fill.limit, "temperature" to 0.1)
            else {
                params["max_tokens"] = fill.limit
                params["temperature"] = 0.1
            }
        }
        return gson.toJson(params)
    }

    internal fun failure(status: Int) = ServiceProblem(when (status) {
        400, 422 -> "模型、参数或所选能力不受支持。请检查接口是否支持该请求。"
        401, 403 -> "认证失败，请检查密钥及模型访问权限。"
        402 -> "服务余额不足。"
        404, 405 -> "接口或模型不存在，请核对地址、模型与补全能力。"
        429 -> "请求过于频繁，请稍后再试。"
        in 500..599 -> "模型服务暂时不可用（HTTP $status）。"
        else -> "服务拒绝了请求（HTTP $status）。"
    })

    // onPiece runs on a worker and must never touch Swing directly.
    suspend fun stream(e: Endpoint, key: String, turns: List<Turn>? = null, fill: Infill? = null,
                       timeoutMs: Long = if (fill == null) 120000 else 8000,
                       onPiece: (String) -> Unit = {}): Reply = withContext(Dispatchers.IO) {
        val uri = e.uri(turns != null)
        val wait = (cooldowns[e.keyId] ?: 0L) - System.currentTimeMillis()
        if (wait > 0) throw ServiceProblem("服务限流，请在 " + ((wait + 999) / 1000) + " 秒后重试。")
        if (e.backend == Backend.DEEPSEEK && key.isBlank()) throw ServiceProblem("请在设置中填写 DeepSeek 密钥。")
        val request = HttpRequest.newBuilder(uri)
            .header("Content-Type", "application/json")
            .header("Accept", if (e.backend == Backend.OLLAMA) "application/x-ndjson" else "text/event-stream")
            .apply { if (key.isNotBlank()) header("Authorization", "Bearer " + key.trim()) }
            .timeout(Duration.ofMillis(timeoutMs))
            .POST(HttpRequest.BodyPublishers.ofString(payload(e, turns, fill))).build()
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Reply> { cont ->
                val body = AtomicReference<InputStream?>()
                val future = http.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                cont.invokeOnCancellation {
                    future.cancel(true)
                    runCatching { body.getAndSet(null)?.close() }
                }
                future.whenCompleteAsync { response, error ->
                    try {
                        if (error != null) throw ServiceProblem("服务连接失败，请检查地址和网络。")
                        body.set(response.body())
                        response.body().use { input ->
                            if (!cont.isActive) return@use
                            if (response.statusCode() == 429) throttle(e, response.headers().firstValue("Retry-After").orElse("30"))
                            if (response.statusCode() !in 200..299) throw failure(response.statusCode())
                            val parsed = read(input, e.backend == Backend.OLLAMA, fill == null) {
                                if (cont.isActive) onPiece(it) else throw CancellationException()
                            }
                            cont.resume(parsed)
                        }
                    } catch (ex: Exception) {
                        if (cont.isActive) cont.resumeWithException(ex as? ServiceProblem ?: ServiceProblem("响应格式异常或传输中断。"))
                    } finally {
                        body.set(null)
                    }
                }
            }
        } ?: throw ServiceProblem("请求超时，请稍后重试。")
    }

    private fun JsonObject.str(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asString
    private fun read(input: InputStream, local: Boolean, chat: Boolean, emit: (String) -> Unit): Reply {
        val answer = StringBuilder()
        var stop: String? = null
        var usage: Usage? = null
        val reader = input.bufferedReader()
        var size = 0
        while (true) {
            val line = reader.readLine()?.trim() ?: break
            size += line.length
            if (size > 4_000_000) throw ServiceProblem("响应过大，已停止。")
            if (line.isBlank() || line.startsWith(':') || line.startsWith("event:")) continue
            val data = line.removePrefix("data:").trim()
            if (data == "[DONE]") break
            val json = JsonParser.parseString(data).asJsonObject
            if (json.has("error")) throw ServiceProblem("模型服务返回错误，请检查模型和接口配置。")
            val piece = if (local) {
                if (json.get("done")?.asBoolean == true) {
                    stop = json.str("done_reason") ?: "stop"
                    usage = Usage(json.get("prompt_eval_count")?.asInt ?: 0, json.get("eval_count")?.asInt ?: 0)
                }
                if (chat) json.getAsJsonObject("message")?.str("content") else json.str("response")
            } else {
                json.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject?.let {
                    usage = Usage(it.get("prompt_tokens")?.asInt ?: 0, it.get("completion_tokens")?.asInt ?: 0)
                }
                val choice = json.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject ?: continue
                stop = choice.str("finish_reason") ?: stop
                if (chat) (choice.get("delta")?.takeIf { it.isJsonObject }?.asJsonObject ?: choice.getAsJsonObject("message"))?.str("content")
                else choice.str("text")
            }
            if (!piece.isNullOrEmpty()) {
                answer.append(piece)
                emit(piece)
            }
            if (local && stop != null) break
        }
        if (answer.isBlank()) throw ServiceProblem("没有收到有效内容，请检查模型是否支持该功能。")
        return Reply(answer.toString(), stop == "stop", usage)
    }
}
