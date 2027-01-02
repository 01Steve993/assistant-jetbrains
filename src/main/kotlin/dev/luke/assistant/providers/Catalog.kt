package dev.luke.assistant

import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

data class ModelInfo(val id: String, val name: String = id, val fim: Boolean? = null, val tariff: Tariff? = null,
                     val chatFill: Boolean = false, val inputs: Set<String>? = null,
                     val parameters: Set<String>? = null, val contextLength: Int? = null,
                     val effortLevels: List<Effort> = emptyList(), val specialty: String? = null,
                     val maxCompletionTokens: Int? = null, val textOutput: Boolean? = null,
                     val publicCatalog: Boolean = false) {
    val acceptsImages get() = inputs?.contains("image")
    val textInput get() = inputs?.contains("text") != false
    val canFill get() = textInput && textOutput != false && specialty == null && (fim != false || chatFill)
    override fun toString() = name
}

object Catalog {
    internal const val CACHE_NANOS = 900_000_000_000L
    // /models also contains embeddings, images, audio and other non-chat endpoints.
    private val textModel = Regex("""(?:gpt-\d+(?:\.\d+)?o?|o\d+)(?:-(?:mini|nano|astra|sol|terra|luna|turbo|chat|latest))*(?:-\d{4}-\d{2}-\d{2})?""")
    // The official /models response usually omits modalities and parameters. These are
    // capability hints for Chat Completions only, never a filter on the returned IDs.
    private val snapshot = Regex("""-\d{4}-\d{2}-\d{2}$""")
    internal fun openAIFamily(id: String) = id.replace(snapshot, "").removeSuffix("-healthcare")
    internal fun isOpenAIAudio(id: String) =
        id.replace(snapshot, "") in setOf("gpt-audio", "gpt-audio-mini", "gpt-audio-1.5")
    private val visionWithTools = setOf(
        "chat-latest", "gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4.1-mini",
        "gpt-5.1", "gpt-5.2", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.5",
        "gpt-5.6", "gpt-5.6-luna", "gpt-5.6-terra", "gpt-5.6-sol", "gpt-6-luna", "gpt-6.1-terra"
    )
    private val vision = visionWithTools + setOf(
        "gpt-6-astra", "gpt-6-sol", "gpt-6.1-sol", "gpt-6.2-astra", "gpt-6.2-sol", "gpt-6.3-astra"
    )
    // These families support strict text schemas. Tools and JSON mode alone do not establish that.
    private val schemas = setOf(
        "gpt-4.1", "gpt-4.1-mini", "gpt-4.1-nano", "gpt-5", "gpt-5-mini", "gpt-5-nano", "gpt-5.1", "gpt-5.2",
        "gpt-5.3-codex", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.5", "gpt-5.5-pro",
        "gpt-5.6", "gpt-5.6-sol", "gpt-5.6-terra", "gpt-5.6-luna", "gpt-6-astra", "gpt-6-sol", "gpt-6-luna",
        "gpt-6.1-sol", "gpt-6.1-terra", "gpt-6.2-astra", "gpt-6.2-sol", "gpt-6.3-astra",
        "o1", "o3", "o3-mini", "o4-mini"
    )
    internal fun supportsSchema(id: String) = when (val family = id.replace(snapshot, "")) {
        "gpt-4o" -> id == family || id >= "gpt-4o-2024-08-06"
        "gpt-4o-mini" -> id == family || id >= "gpt-4o-mini-2024-07-18"
        else -> family in schemas
    }

    fun openAIModels(entries: List<ModelInfo>) = entries
        .sortedByDescending { Effort.choices(Backend.COMPATIBLE, it.id).size > 1 || Effort.responsesLevels(it.id) != null }
        .map { model ->
            val family = openAIFamily(model.id)
            val responses = Effort.responsesLevels(model.id) != null
            val audio = isOpenAIAudio(model.id)
            val hints = buildSet {
                if (responses || family in visionWithTools) add("tools")
                if (supportsSchema(model.id)) add("structured_outputs")
                if (responses || family in vision && Effort.choices(Backend.COMPATIBLE, family).size > 1) add("reasoning")
            }
            model.copy(fim = false, chatFill = responses || textModel.matches(model.id),
                inputs = model.inputs ?: when {
                    responses || family in vision -> setOf("text", "image")
                    audio -> setOf("text", "audio")
                    else -> null
                },
                parameters = model.parameters ?: hints.ifEmpty { null },
                specialty = if (audio) "需要语音输入或输出" else model.specialty)
        }

    private fun routerSpecialty(id: String) = when (id.removeSuffix(":free")) {
        "scaledown/toolcall", "scaledown/toolcall-fast" -> "仅返回工具调用"
        "scaledown/extract" -> "实体提取"
        "scaledown/summarize" -> "摘要"
        "morph/morph-v3-fast", "relace/relace-apply-3" -> "代码补丁专用"
        "tencent/hy-mt2-30b-a3b" -> "翻译"
        "perplexity/sonar-deep-research" -> "联网研究"
        else -> null
    }

    private data class Entry(val at: Long, val list: List<ModelInfo>)
    private class Slot(val fingerprint: List<Byte>) {
        val lock = Mutex()
        var cached: Entry? = null
    }
    private val cache = ConcurrentHashMap<String, Slot>()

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
                if (id == AUTO_MODEL) return@mapNotNull null
                fun strings(field: com.google.gson.JsonElement?) = field?.takeUnless { it.isJsonNull }?.asJsonArray
                    ?.map { require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString }?.toSet()
                val architecture = obj["architecture"]?.takeIf { it.isJsonObject }?.asJsonObject
                val inputs = strings(architecture?.get("input_modalities") ?: obj["input_modalities"])
                val outputs = strings(architecture?.get("output_modalities") ?: obj["output_modalities"])
                val router = backend == Backend.OPENROUTER
                val parameters = strings(obj["supported_parameters"])
                val endpoints = if (router) strings(obj["endpoints"]) else null
                if (router) {
                    if (inputs?.contains("text") == false || outputs?.contains("text") == false ||
                        endpoints?.contains("/api/v1/chat/completions") == false || id.endsWith(":batch")) return@mapNotNull null
                }
                val flags = obj["capabilities"] ?: obj["api_capabilities"]
                val deepSeek = backend == Backend.DEEPSEEK
                val native = deepSeek && id in setOf("deepseek-flash", "deepseek-v4-pro")
                val fim = when {
                    ali || router -> false
                    flags?.isJsonObject == true && flags.asJsonObject.has("fim") -> flags.asJsonObject["fim"].takeIf {
                        it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
                    }?.asBoolean
                    flags?.isJsonArray == true && flags.asJsonArray.any { it.isJsonPrimitive && it.asString == "fim" } -> true
                    deepSeek -> native
                    else -> null
                }
                val tariff = when (backend) {
                    Backend.BAILIAN -> bailianTariff(obj["prices"])
                    Backend.OPENROUTER -> openRouterTariff(obj["pricing"])
                    else -> null
                }
                val vision = when {
                    flags?.isJsonObject == true -> flags.asJsonObject["vision"]
                        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
                    flags?.isJsonArray == true && flags.asJsonArray.any { it.isJsonPrimitive && it.asString == "vision" } -> true
                    else -> null
                }
                val declared = inputs ?: vision?.let { if (it) setOf("text", "image") else setOf("text") }
                val levels = if (deepSeek) obj["effort"]?.takeIf { it.isJsonObject }?.asJsonObject?.get("supported_levels")
                    else obj["reasoning"]?.takeIf { it.isJsonObject }?.asJsonObject?.get("supported_efforts")
                // OpenRouter distinguishes an explicit null (all gateway levels) from an omitted selector.
                val efforts = if (router && levels?.isJsonNull == true) Effort.entries.filterNot { it == Effort.DEFAULT }
                else strings(levels).orEmpty().mapNotNull { name ->
                    Effort.entries.firstOrNull { it != Effort.DEFAULT && it.name.lowercase() == name }
                }
                val window = obj[if (deepSeek) "context_window" else "context_length"]
                val provider = obj["top_provider"]?.takeIf { it.isJsonObject }?.asJsonObject
                val chatFill = router && endpoints != null && declared?.contains("text") == true &&
                    outputs?.contains("text") == true && parameters?.any { it == "max_tokens" || it == "max_completion_tokens" } == true
                ModelInfo(id, value("name") ?: id, fim, tariff, chatFill, inputs = declared,
                    parameters = parameters ?: if (native) setOf("tools") else null,
                    contextLength = window?.toString()?.toIntOrNull()?.takeIf { it > 0 },
                    effortLevels = if (deepSeek && levels?.isJsonArray == true) (listOf(Effort.NONE) + efforts).distinct() else efforts,
                    textOutput = outputs?.contains("text"),
                    specialty = when {
                        outputs?.contains("text") == false -> "不支持文本输出"
                        backend == Backend.OPENROUTER -> routerSpecialty(id)
                        else -> null
                    },
                    maxCompletionTokens = (provider?.get("max_completion_tokens") ?: obj["max_output_tokens"])
                        ?.toString()?.toIntOrNull()?.takeIf { it > 0 })
            }
            return Page(entries.distinctBy { it.id }, array.size(), total)
        } catch (_: RuntimeException) { throw ServiceProblem("模型列表格式异常，请检查服务地址。") }
    }

    // A failed credential or an empty account catalog must never trigger a broader query.
    fun fallbackUri(e: Endpoint, status: Int): URI? =
        if (e.backend == Backend.OPENROUTER && status in setOf(404, 405, 501)) e.modelsUri().resolve("../models") else null

    suspend fun list(e: Endpoint, key: String, refresh: Boolean = false): List<ModelInfo> = withContext(Dispatchers.IO) {
        val uri = e.modelsUri()
        if (e.requiresKey && key.isBlank()) throw ServiceProblem("请填写 API Key。")
        if (e.backend == Backend.BAILIAN && key.startsWith("sk-sp-"))
            throw ServiceProblem("请使用北京地域的百炼通用 API Key。")
        val fingerprint = keyFingerprint(key)
        val cacheKey = e.backend.name + "|" + uri
        // Late responses for a replaced key stay in the old slot, invisible to the new account.
        val slot = cache.compute(cacheKey) { _, old -> if (old?.fingerprint == fingerprint) old else Slot(fingerprint) }!!
        slot.lock.withLock {
            val previous = slot.cached
            if (!refresh && previous != null && System.nanoTime() - previous.at < CACHE_NANOS)
                return@withLock previous.list
            slot.cached = null
            val pages = mutableListOf<ModelInfo>()
            var received = 0
            var number = 1
            do {
                val target = if (e.backend == Backend.BAILIAN)
                    URI("$uri?capabilities=TG&language=zh-CN&page_no=$number&page_size=50") else uri
                suspend fun fetch(url: URI): HttpResponse<String> {
                    val request = HttpRequest.newBuilder(url)
                        .timeout(Duration.ofSeconds(if (e.backend == Backend.OPENROUTER) 40 else 12))
                        .apply { if (key.isNotBlank()) header("Authorization", "Bearer " + key.trim()) }.GET().build()
                    return try {
                        runInterruptible { Client.http.send(request, HttpResponse.BodyHandlers.ofString()) }
                    } catch (_: java.io.IOException) { throw ServiceProblem("无法连接模型列表，请检查网络后刷新。") }
                }
                val first = fetch(target)
                val fallback = fallbackUri(e, first.statusCode())
                val response = fallback?.let { fetch(it) } ?: first
                when (response.statusCode()) {
                    429 -> throw Client.limited(e, response.body(), response.headers())
                    404, 405, 501 -> throw ServiceProblem(if (e.backend == Backend.OPENROUTER)
                        "OpenRouter 模型目录不可用，请稍后刷新。" else "该服务不支持模型列表，可在高级设置中手填 ID。")
                    !in 200..299 -> throw Client.failure(response.statusCode())
                }
                val page = page(response.body(), e.backend, number)
                pages.addAll(if (fallback == null) page.entries else page.entries.map { it.copy(publicCatalog = true) })
                received += page.count
                if (received >= page.total) break
                if (page.count == 0 || number >= 500) throw ServiceProblem("模型列表分页未完成，请刷新。")
                number++
            } while (true)
            val entries = pages.distinctBy { it.id }
            val choices = if (e.officialOpenAI) openAIModels(entries) else entries
            ensureActive()
            slot.cached = Entry(System.nanoTime(), choices)
            choices
        }
    }

    suspend fun verify(e: Endpoint, key: String, requested: List<String> = emptyList()): String = withContext(Dispatchers.IO) {
        require(e.backend == Backend.OPENROUTER)
        if (requested.size > 6) throw ServiceProblem("一次最多测试 6 个模型。")
        val now = System.currentTimeMillis()
        val eligible = list(e, key, true).filter { model ->
            val rates = model.tariff?.rates(64, now)
            rates != null && rates.input <= 2.toBigDecimal() && rates.output <= 8.toBigDecimal()
        }
        val checks = if (requested.isEmpty()) eligible.filter { it.specialty == null && !it.publicCatalog }.take(6)
        else requested.distinct().map { id ->
            eligible.find { it.id == id } ?: throw ServiceProblem("模型不在目录内，或单价超出短测范围。")
        }
        if (checks.isEmpty()) throw ServiceProblem("没有符合条件的待验证模型。")
        var passed = 0
        var cost: java.math.BigDecimal? = java.math.BigDecimal.ZERO
        for (model in checks) {
            ensureActive()
            try {
                val target = e.copy(model = model.id, effort = Effort.DEFAULT)
                val reply = Client.stream(target, key, turns = listOf(Turn("user", "Reply only OK.")),
                    timeoutMs = 25000, outputLimit = 48)
                if (reply.finished) passed++
                cost = reply.reported?.let { cost?.plus(it.amount) }
            } catch (problem: ServiceProblem) {
                if (problem.status !in listOf(403, 404) && problem.usage == null) throw problem
                cost = problem.reported?.let { cost?.plus(it.amount) }
            }
        }
        if (passed == 0) throw ServiceProblem("未获得完整回复。权限限制或短测试输出不足都可能导致复查未通过。")
        "通过 $passed/${checks.size} · " + (cost?.let { "USD " + it.stripTrailingZeros().toPlainString() } ?: "费用未完整返回")
    }

    internal fun invalidate(e: Endpoint, key: String): Boolean {
        val name = e.backend.name + "|" + e.modelsUri()
        val slot = cache[name] ?: return false
        return slot.fingerprint == keyFingerprint(key) && cache.remove(name, slot)
    }

    suspend fun requireModel(e: Endpoint, key: String): ModelInfo {
        list(e, key).firstOrNull { it.id == e.model }?.let { return it }
        throw ServiceProblem("当前目录没有该模型，请刷新列表并重新选择。")
    }
}
