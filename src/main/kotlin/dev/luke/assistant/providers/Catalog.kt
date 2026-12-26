package dev.luke.assistant

import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

data class ModelInfo(val id: String, val name: String = id, val fim: Boolean? = null) {
    override fun toString() = name
}

object Catalog {
    private data class Entry(val fingerprint: List<Byte>, val at: Long, val list: List<ModelInfo>)
    private val cache = mutableMapOf<String, Entry>()
    private val lock = Mutex()

    fun parse(json: String, backend: Backend): List<ModelInfo> {
        try {
            val root = JsonParser.parseString(json).asJsonObject
            val local = backend == Backend.OLLAMA
            val array = root.getAsJsonArray(if (local) "models" else "data")
            return array.map { item ->
                val obj = item.asJsonObject
                fun value(field: String) = obj[field]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString?.trim()?.takeIf { it.length in 1..256 && it.none(Char::isISOControl) && '<' !in it }
                val id = requireNotNull(value(if (local) "name" else "id"))
                val flags = obj["capabilities"] ?: obj["api_capabilities"]
                val fim = when {
                    backend == Backend.DEEPSEEK && id in setOf("deepseek-flash", "deepseek-v4-pro") -> true
                    flags?.isJsonObject == true -> flags.asJsonObject["fim"]?.takeIf {
                        it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
                    }?.asBoolean
                    flags?.isJsonArray == true && flags.asJsonArray.any { it.isJsonPrimitive && it.asString == "fim" } -> true
                    else -> null
                }
                ModelInfo(id, value("name") ?: id, fim)
            }.distinctBy { it.id }
        } catch (_: RuntimeException) { throw ServiceProblem("模型列表格式异常，请检查服务地址。") }
    }

    suspend fun list(e: Endpoint, key: String, refresh: Boolean = false) = withContext(Dispatchers.IO) {
        val uri = e.modelsUri()
        if (e.backend == Backend.DEEPSEEK && key.isBlank()) throw ServiceProblem("请填写 API Key。")
        val fingerprint = keyFingerprint(key)
        lock.withLock {
            val previous = cache[uri.toString()]
            if (!refresh && previous?.fingerprint == fingerprint && System.nanoTime() - previous.at < 900_000_000_000L)
                return@withLock previous.list
            val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(12))
                .apply { if (key.isNotBlank()) header("Authorization", "Bearer " + key.trim()) }.GET().build()
            val response = try {
                runInterruptible { Client.http.send(request, HttpResponse.BodyHandlers.ofString()) }
            } catch (_: java.io.IOException) { throw ServiceProblem("无法连接模型列表，请检查网络后刷新。") }
            when (response.statusCode()) {
                429 -> throw Client.limited(e, response.body(), response.headers())
                404, 405, 501 -> throw ServiceProblem("该服务不支持模型列表，可在高级设置中手填 ID。")
                !in 200..299 -> throw Client.failure(response.statusCode())
            }
            val entries = parse(response.body(), e.backend)
            val choices = if (e.officialOpenAI) entries
                .sortedByDescending { Effort.choices(e.backend, it.id).size > 1 }
                .map { it.copy(fim = it.fim ?: false) }
                else entries
            ensureActive()
            cache[uri.toString()] = Entry(fingerprint, System.nanoTime(), choices)
            choices
        }
    }
}
