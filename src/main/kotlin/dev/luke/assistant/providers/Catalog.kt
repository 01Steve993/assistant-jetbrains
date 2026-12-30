package dev.luke.assistant

import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

data class ModelInfo(val id: String, val name: String = id, val fim: Boolean? = null, val tariff: Tariff? = null,
                     val chatFill: Boolean = false) {
    val canFill get() = fim != false || chatFill
    override fun toString() = name
}

object Catalog {
    // /models also contains embeddings, images, audio and other non-chat endpoints.
    private val textModel = Regex("""(?:gpt-\d+(?:\.\d+)?o?|o\d+)(?:-(?:mini|nano|astra|sol|terra|luna|turbo|chat|latest))*(?:-\d{4}-\d{2}-\d{2})?""")
    fun openAIModels(entries: List<ModelInfo>) = entries
        .sortedByDescending { Effort.choices(Backend.COMPATIBLE, it.id).size > 1 }
        .map { it.copy(fim = false, chatFill = textModel.matches(it.id)) }

    private data class Entry(val fingerprint: List<Byte>, val at: Long, val list: List<ModelInfo>)
    private val cache = mutableMapOf<String, Entry>()
    private val lock = Mutex()

    private data class Page(val entries: List<ModelInfo>, val count: Int, val total: Int)
    fun parse(json: String, backend: Backend): List<ModelInfo> = page(json, backend, 1).entries

    private fun page(json: String, backend: Backend, number: Int): Page {
        try {
            val root = JsonParser.parseString(json).asJsonObject
            val local = backend == Backend.OLLAMA
            val ali = backend == Backend.BAILIAN
            val data = if (ali) {
                if (root["success"]?.toString() == "false") throw ServiceProblem("百炼拒绝查询模型，请核对北京地域与业务空间的密钥。")
                root.getAsJsonObject("output")
            } else root
            val array = data.getAsJsonArray(if (local || ali) "models" else "data")
            val total = if (ali) {
                require(data["page_no"].toString().toInt() == number)
                data["total"].toString().toInt().also { require(it in 0..10000) }
            } else array.size()
            val entries = array.mapNotNull { item ->
                val obj = item.asJsonObject
                fun value(field: String) = obj[field]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString?.trim()?.takeIf { it.length in 1..256 && it.none(Char::isISOControl) && '<' !in it }
                val id = requireNotNull(value(when { local -> "name"; ali -> "model"; else -> "id" }))
                if (backend == Backend.OPENROUTER) {
                    val architecture = obj.getAsJsonObject("architecture")
                    if (architecture != null && listOf("input_modalities", "output_modalities").any { field ->
                        architecture.getAsJsonArray(field)?.none { it.asString == "text" } == true
                    }) return@mapNotNull null
                }
                val flags = obj["capabilities"] ?: obj["api_capabilities"]
                val fim = when {
                    ali || backend == Backend.OPENROUTER -> false
                    backend == Backend.DEEPSEEK && id in setOf("deepseek-flash", "deepseek-v4-pro") -> true
                    flags?.isJsonObject == true -> flags.asJsonObject["fim"]?.takeIf {
                        it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
                    }?.asBoolean
                    flags?.isJsonArray == true && flags.asJsonArray.any { it.isJsonPrimitive && it.asString == "fim" } -> true
                    else -> null
                }
                val tariff = when (backend) {
                    Backend.BAILIAN -> bailianTariff(obj["prices"])
                    Backend.OPENROUTER -> openRouterTariff(obj["pricing"])
                    else -> null
                }
                ModelInfo(id, value("name") ?: id, fim, tariff)
            }
            return Page(entries.distinctBy { it.id }, array.size(), total)
        } catch (_: RuntimeException) { throw ServiceProblem("模型列表格式异常，请检查服务地址。") }
    }

    suspend fun list(e: Endpoint, key: String, refresh: Boolean = false) = withContext(Dispatchers.IO) {
        val uri = e.modelsUri()
        if (e.requiresKey && key.isBlank()) throw ServiceProblem("请填写 API Key。")
        if (e.backend == Backend.BAILIAN && key.startsWith("sk-sp-"))
            throw ServiceProblem("请使用北京地域的百炼通用 API Key。")
        val fingerprint = keyFingerprint(key)
        val cacheKey = e.backend.name + "|" + uri
        lock.withLock {
            val previous = cache[cacheKey]
            if (!refresh && previous?.fingerprint == fingerprint && System.nanoTime() - previous.at < 900_000_000_000L)
                return@withLock previous.list
            if (e.backend == Backend.OPENROUTER) cache.remove(cacheKey)
            val pages = mutableListOf<ModelInfo>()
            var received = 0
            var number = 1
            do {
                val target = if (e.backend == Backend.BAILIAN)
                    URI("$uri?capabilities=TG&language=zh-CN&page_no=$number&page_size=50") else uri
                val request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(12))
                    .apply { if (key.isNotBlank()) header("Authorization", "Bearer " + key.trim()) }.GET().build()
                val response = try {
                    runInterruptible { Client.http.send(request, HttpResponse.BodyHandlers.ofString()) }
                } catch (_: java.io.IOException) { throw ServiceProblem("无法连接模型列表，请检查网络后刷新。") }
                when (response.statusCode()) {
                    429 -> throw Client.limited(e, response.body(), response.headers())
                    404, 405, 501 -> throw ServiceProblem(if (e.backend == Backend.OPENROUTER)
                        "OpenRouter 账号模型目录不可用，请稍后刷新。" else "该服务不支持模型列表，可在高级设置中手填 ID。")
                    !in 200..299 -> throw Client.failure(response.statusCode())
                }
                val page = page(response.body(), e.backend, number)
                pages.addAll(page.entries)
                received += page.count
                if (received >= page.total) break
                if (page.count == 0 || number >= 500) throw ServiceProblem("模型列表分页未完成，请刷新。")
                number++
            } while (true)
            val entries = pages.distinctBy { it.id }
            val choices = if (e.officialOpenAI) openAIModels(entries) else entries
            ensureActive()
            cache[cacheKey] = Entry(fingerprint, System.nanoTime(), choices)
            choices
        }
    }

    suspend fun requireModel(e: Endpoint, key: String): ModelInfo =
        list(e, key).firstOrNull { it.id == e.model }
            ?: throw ServiceProblem("当前密钥的模型目录中没有此模型，请刷新并重新选择。")
}
