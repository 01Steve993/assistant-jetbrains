package dev.luke.assistant

import com.google.gson.Gson
import com.google.gson.JsonParser

internal suspend fun providerChecks(verify: (Boolean) -> Unit) {
    val openai = Endpoint(Backend.COMPATIBLE, Backend.COMPATIBLE.base, "gpt-6.1-terra", "chat")
    val tariff = checkNotNull(officialTariff(openai))
    val beforeSend = RequestBudget("1".toBigDecimal(), "USD")
    val denied = TaskTrace(Effort.DEFAULT, beforeSend, model = "initial").apply { this.tariff = tariff }
    denied.switchTo(openai, RoundIssue.CITATION)
    val rejection = runCatching {
        denied.request(emptyList(), 20, RequestKind.UPGRADE) { throw ServiceProblem("blocked locally") }
    }.exceptionOrNull()
    verify(rejection is ServiceProblem && denied.finish().rounds == 0 && beforeSend.stopped == null)
    val rates = checkNotNull(tariff.rates(12000, 0))
    val details = """{"cached_tokens":4000,"cache_write_tokens":7000,
        "cache_write_tokens_details":{"ttl_30m_tokens":3000,"ttl_12h_tokens":4000}}""".replace("\n", "")
    fun chat(value: String) = """data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}],"usage":{"prompt_tokens":12000,"completion_tokens":2,"prompt_tokens_details":$value}}"""
    fun response(value: String) = """data: {"type":"response.output_text.delta","delta":"ok"}
        |data: {"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":12000,"output_tokens":2,"input_tokens_details":$value}}}
    """.trimMargin()
    fun read(value: String, backend: Backend = Backend.COMPATIBLE, responses: Boolean = false) =
        Client.read(value.byteInputStream(), backend, true, responses) {}
    val expected = Usage(12000, 2, 4000, 7000, 3000, 4000)
    val settlement = TaskTrace(Effort.DEFAULT, null).apply { this.tariff = tariff }
    settlement.request(emptyList(), 128) { read(chat(details)) }
    verify(settlement.finish().cacheSavings?.compareTo("-0.00295".toBigDecimal()) == 0)
    val protected = RequestBudget("1".toBigDecimal(), "USD")
    verify(protected.reserve(emptyList(), 128, tariff) == rates.reserve(64, 128))
    for (reply in listOf(read(chat(details)), read(response(details), responses = true), read(chat(details), Backend.OPENROUTER))) {
        verify(reply.usage == expected)
        verify(tariff.estimate(reply.usage!!, 0)?.amount?.compareTo("0.01496".toBigDecimal()) == 0)
        verify(rates.cacheSavings(reply.usage)!!.compareTo("-0.00295".toBigDecimal()) == 0)
    }
    val aggregate = read(chat("""{"cached_tokens":4000,"cache_write_tokens":7000}""")).usage!!
    verify(aggregate == Usage(12000, 2, 4000, 7000))
    verify(rates.estimate(aggregate)?.compareTo("0.00996".toBigDecimal()) == 0)
    verify(rates.estimate(Usage(12000, 2, 4000, 0))?.compareTo("0.00821".toBigDecimal()) == 0)
    verify(rates.estimate(Usage(12000, 2, 4000)) == null && rates.estimate(Usage(12000, 2, null, 0)) == null)
    verify(rates.estimate(Usage(0, 1))?.compareTo("0.000005".toBigDecimal()) == 0)
    verify(rates.reserve(12000, 2).compareTo("0.03001".toBigDecimal()) == 0)
    verify(tariff.rates(272000, 0) == rates && tariff.rates(272001, 0)?.cacheWrite12h?.compareTo("5".toBigDecimal()) == 0)
    val alias = officialTariff(openai.copy(model = "gpt-5.6"))?.rates(500, 0)
    verify(alias?.cacheWrite?.compareTo("6.25".toBigDecimal()) == 0)
    verify(alias == officialTariff(openai.copy(model = "gpt-5.6-sol"))?.rates(500, 0))
    val legacy = checkNotNull(officialTariff(openai.copy(model = "gpt-5.5"))).rates(500, 0)!!
    verify(legacy.cacheWrite == null && legacy.estimate(Usage(100, 2, 50))?.compareTo("0.000335".toBigDecimal()) == 0)
    verify(legacy.estimate(expected) == null)
    verify(Gson().fromJson("""{"input":100,"output":2,"cachedInput":50}""", Usage::class.java) == Usage(100, 2, 50))
    for (invalid in listOf(details.replace("3000", "3001"), details.replace("7000", "9000"),
        details.replace("3000", "\"3000\""), details.replace("7000", "-1"), details.replace("7000", "1.5"),
        details.replace("ttl_12h_tokens", "ttl_24h_tokens"), details.replace("3000", "2147483647"))) {
        val observed = read(chat(invalid)).usage!!
        verify(observed.input == 12000 && observed.output == 2 && rates.estimate(observed) == null)
    }
    verify(rates.estimate(expected.copy(cacheWrite12h = null)) == null)
    verify(rates.estimate(expected.copy(cachedInput = 6000)) == null)
    verify(rates.estimate(expected.copy(cacheWrite30m = 3001)) == null)
    val price = """{"prompt":"1e-6","completion":"5e-6","input_cache_read":"5e-8","input_cache_write":"0.00000125","overrides":[{"min_prompt_tokens":12000,"input_cache_write":"2e-6"}]}"""
    val router = checkNotNull(openRouterTariff(JsonParser.parseString(price)))
    verify(router.estimate(aggregate, 0)?.amount?.compareTo("0.00996".toBigDecimal()) == 0)
    verify(router.estimate(aggregate.copy(input = 12001), 0)?.amount?.compareTo("0.015211".toBigDecimal()) == 0)
    verify(router.estimate(expected, 0) == null)
    verify(openRouterTariff(JsonParser.parseString(price.replace("0.00000125", "-1"))) == null)
    val trace = TaskTrace(Effort.DEFAULT, null)
    trace.tariff = router
    val cost = chat(details).replace("\"prompt_tokens\":", "\"cost\":0,\"cost_details\":{\"upstream_inference_cost\":0.5},\"prompt_tokens\":")
    trace.request(emptyList(), 10) { read(cost, Backend.OPENROUTER) }
    verify(trace.finish().let { it.cost?.signum() == 0 && it.costSource == "reported" })
    val custom = PriceFields("1", "5", "0.05", "1.25", "2.50")
    verify(custom.rates()?.estimate(expected)?.compareTo("0.01496".toBigDecimal()) == 0)
    verify(custom.copy(write = "-0.1").rates() == null && custom.copy(write12h = "oops").rates() == null)
    verify(custom.copy(write = "").rates() == null)
    val extra = UpgradePreferences()
    val current = Config(configured = true, nextEdits = false, prices = mapOf("example" to custom))
    val downgraded = current.copy(nextEdits = true, prices = mapOf("example" to custom.copy(write = "", write12h = "")))
    extra.remember(current)
    verify(extra.restore(downgraded) == current)
    verify(extra.restore(downgraded.copy(prices = emptyMap())).prices.isEmpty())
    val changed = downgraded.prices.getValue("example").copy(input = "5")
    verify(extra.restore(downgraded.copy(prices = mapOf("example" to changed))).prices["example"] == changed)
    extra.remember(downgraded)
    verify(extra.restore(downgraded) == downgraded)
    routerChecks(verify)
    streamChecks(verify)
    longStreamChecks(verify)
}

private fun routerChecks(verify: (Boolean) -> Unit) {
    val backend = Backend.OPENROUTER
    val profile = Profile(backend, backend.base, "vendor/code")
    val config = Config(chat = profile, fill = profile)
    val endpoint = config.target(false)
    val entry = """{"id":"vendor/code","name":"A long model name for code with text input",
        "architecture":{"input_modalities":["text"],"output_modalities":["text"]},
        "endpoints":["/api/v1/chat/completions"],"supported_parameters":["max_tokens","reasoning","structured_outputs"],
        "top_provider":{"max_completion_tokens":96},"reasoning":{"supported_efforts":["high","low","none"]}}"""
    fun parse(raw: String) = Catalog.parse("""{"data":[$raw]}""", backend).single()
    val info = parse(entry)
    verify(info.canFill && info.chatFill && info.fim == false && !info.publicCatalog)
    verify(!parse(entry.replace("\"max_tokens\"", "\"tools\"")).canFill)
    verify(!parse(entry.replace("\"vendor/code\"", "\"scaledown/toolcall\"")).canFill)
    verify(!parse("""{"id":"openai/gpt-5.4-mini"}""").canFill)
    verify(endpoint.copy(model = "openai/gpt-5.4-mini").chatEfforts(null) == listOf(Effort.DEFAULT))
    verify(endpoint.fillEfforts(info) == listOf(Effort.NONE, Effort.LOW, Effort.HIGH))
    verify(endpoint.chatEfforts(parse(entry.replace("[\"high\",\"low\",\"none\"]", "null"))).toSet() == Effort.entries.toSet())
    verify(endpoint.chatEfforts(parse(entry.replace("supported_efforts", "other"))) == listOf(Effort.DEFAULT))
    verify(endpoint.chatEfforts(info.copy(parameters = setOf("max_tokens"))) == listOf(Effort.DEFAULT))
    verify(endpoint.chatEfforts(info.copy(parameters = setOf("reasoning_effort"))).contains(Effort.HIGH))
    val saved = config.withEffort(Effort.HIGH, info = info).withFillEffort(Effort.LOW, info)
    verify(saved.target(true).effort == Effort.HIGH && saved.target(false).effort == Effort.LOW)
    verify(saved.target(true).keyId == saved.target(false).keyId)
    verify(saved.copy(share = false).target(true).keyId != saved.copy(share = false).target(false).keyId)
    verify(runCatching { saved.withFillEffort(Effort.MAX, info) }.isFailure)
    val fill = Infill("left", "right", 128)
    fun request(target: Endpoint, model: ModelInfo) =
        JsonParser.parseString(Client.payload(target, null, fill, info = model)).asJsonObject
    val body = request(saved.target(false), info)
    verify(body["max_tokens"].asInt == 96 && !body.has("prompt") && !body.has("suffix") && !body.has("temperature"))
    verify(body["messages"].asJsonArray.last().asJsonObject["content"].asString == """{"prefix":"left","suffix":"right"}""")
    verify(body["reasoning"].asJsonObject["effort"].asString == "low" && body["provider"].asJsonObject["require_parameters"].asBoolean)
    verify(request(endpoint, info)["reasoning"].asJsonObject["effort"].asString == "none")
    val alternate = request(saved.target(false), info.copy(parameters = setOf("max_completion_tokens", "reasoning_effort")))
    verify(alternate["max_completion_tokens"].asInt == 96 && alternate["reasoning_effort"].asString == "low")
    verify(!alternate.has("max_tokens") && !alternate.has("reasoning"))
    verify(runCatching { request(endpoint, info.copy(parameters = setOf("reasoning"))) }.isFailure)
    verify(runCatching { request(endpoint, info.copy(chatFill = false)) }.isFailure)
    verify(runCatching { request(saved.target(false), info.copy(effortLevels = listOf(Effort.HIGH))) }.isFailure)
    val prompt = "请返回 JSON 数组，另附引用行号"
    verify(CitedJson.requested(endpoint, prompt, info) == CitedJson.ARRAY)
    verify(CitedJson.requested(endpoint, prompt, info.copy(publicCatalog = true)) == null)
    verify(CitedJson.requested(endpoint, prompt, info.copy(id = "different")) == null)
    verify(CitedJson.requested(endpoint, prompt, info.copy(parameters = setOf("response_format"))) == null)
    val turns = listOf(Turn("user", prompt))
    val strict = JsonParser.parseString(Client.payload(endpoint, turns, null, citedJson = true, info = info)).asJsonObject
    verify(strict["provider"].asJsonObject["require_parameters"].asBoolean && strict.has("response_format"))
    verify(runCatching { Client.payload(endpoint, turns, null, citedJson = true) }.isFailure)
    val official = Endpoint(Backend.COMPATIBLE, Backend.COMPATIBLE.base, "gpt-5.4-pro", "chat")
    verify(runCatching { Client.payload(official, turns, null, citedJson = true) }.isFailure)
    verify(CitedJson.requested(official.copy(model = "gpt-6.3-astra"), prompt) == CitedJson.ARRAY)
    verify(CitedJson.requested(official.copy(model = "gpt-6.3-astra-preview"), prompt) == null)
    verify(CitedJson.requested(official.copy(model = "gpt-4o-2024-05-13"), prompt) == null)
    verify(CitedJson.requested(official.copy(model = "gpt-4o-2024-08-06"), prompt) == CitedJson.ARRAY)
    verify(CitedJson.requested(official.copy(model = "gpt-4o-2024-01-01"), prompt) == null)
    for (id in listOf("gpt-5.6", "gpt-5.5-pro", "o1", "o3", "o3-mini", "o4-mini")) {
        val supported = official.copy(model = id)
        verify(CitedJson.requested(supported, prompt) == CitedJson.ARRAY)
        val json = JsonParser.parseString(Client.payload(supported, turns, null, citedJson = true)).asJsonObject
        if (id == "gpt-5.5-pro") verify(!json["stream"].asBoolean && json["text"].asJsonObject["format"].asJsonObject["strict"].asBoolean)
        else verify(json["response_format"].asJsonObject["json_schema"].asJsonObject["strict"].asBoolean)
    }
    verify(CitedJson.requested(official.copy(model = "gpt-5.2-pro"), prompt) == null)
    verify(CitedJson.requested(official.copy(model = "o1-preview"), prompt) == null)
    verify(CitedJson.requested(official.copy(model = "gpt-5.6"), prompt,
        ModelInfo("gpt-5.6", parameters = setOf("response_format"))) == null)
    verify(runCatching { Client.payload(official.copy(effort = Effort.NONE), turns, null) }.isFailure)
    verify(runCatching { Client.payload(official.copy(model = "gpt-6.3-astra", effort = Effort.MAX), turns, null) }.isFailure)
}

private fun streamChecks(verify: (Boolean) -> Unit) {
    val pieces = mutableListOf<String>()
    fun read(body: String, backend: Backend = Backend.COMPATIBLE, responses: Boolean = false, chat: Boolean = true) =
        Client.read(body.byteInputStream(), backend, chat, responses) { pieces.add(it) }
    val usage = """"prompt_tokens":10,"completion_tokens":3,"cost":0.0005"""
    val event = """data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}],"usage":{$usage}}"""
    val empty = event.replace("\"stop\"", "null")
    val incomplete = runCatching { read(empty, Backend.OPENROUTER) }.exceptionOrNull()
    verify(incomplete is ServiceProblem && incomplete.issue == RoundIssue.STREAM_INCOMPLETE && incomplete.usage == Usage(10, 3))
    for (failure in listOf(event.replace("\"content\"", "\"refusal\":\"private\",\"content\""),
        event.replace("\"stop\"", "\"content_filter\""), event.replace("\"stop\"", "\"error\""),
        event + "\ndata: {broken")) {
        pieces.clear()
        val ex = runCatching { read(failure, Backend.OPENROUTER) }.exceptionOrNull()
        verify(ex is ServiceProblem && ex.issue == RoundIssue.STREAM_ERROR && ex.usage == Usage(10, 3) &&
            ex.reported?.amount == "0.0005".toBigDecimal() && "private" !in ex.message.orEmpty())
        if ("refusal" in failure) verify(pieces.isEmpty())
    }
    for (raw in listOf("""{"message":{"content":"partial"},"done":false}""",
        """{"message":{"content":"partial"},"done":"true"}""",
        """{"message":{"content":true},"done":true}""")) {
        verify(runCatching { read(raw, Backend.OLLAMA) }.exceptionOrNull() is ServiceProblem)
    }
    val billed = """"usage":{"input_tokens":10,"output_tokens":3}"""
    val text = """{"type":"output_text","text":"done"}"""
    val packet = """{"object":"response","status":"completed","output":[{"type":"reasoning","summary":[]},{"type":"message","phase":"commentary","content":[{"type":"output_text","text":"hidden"}]},{"type":"message","phase":"final_answer","content":[$text]}],$billed}"""
    pieces.clear()
    val whole = Client.readResponse(packet.byteInputStream()) { pieces.add(it) }
    verify(whole.finished && whole.text == "done" && pieces == listOf("done") && whole.usage == Usage(10, 3))
    val refused = packet.replace(text, """{"type":"refusal","refusal":"private"}""")
    val incompleteResponse = packet.replace(""""status":"completed"""", """"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"}""")
    verify(Client.readResponse(incompleteResponse.byteInputStream()) {}.finishReason == "length")
    pieces.clear()
    val synchronous = runCatching { Client.readResponse(refused.byteInputStream()) { pieces.add(it) } }.exceptionOrNull()
    verify(synchronous is ServiceProblem && synchronous.usage == Usage(10, 3) && pieces.isEmpty())
    val streamed = runCatching {
        read("""data: {"type":"response.output_text.delta","delta":"decoy"}
            |data: {"type":"response.completed","response":$refused}""".trimMargin(), responses = true)
    }.exceptionOrNull()
    verify(streamed is ServiceProblem && streamed.usage == Usage(10, 3) && "private" !in streamed.message.orEmpty())
    val direct = Catalog.parse("""{"data":[{"id":"deepseek-flash","capabilities":{"fim":false}},
        {"id":"deepseek-v4-pro","effort":{"supported_levels":[]}},{"id":"unknown-model"}]}""", Backend.DEEPSEEK)
    verify(direct.filter { it.canFill }.map { it.id } == listOf("deepseek-v4-pro"))
    verify(direct[1].effortLevels == listOf(Effort.NONE))
    val deepSeek = """data: {"choices":[{"text":"x","finish_reason":"stop"}]}
        |data: {"choices":[],"usage":{$usage,"prompt_cache_hit_tokens":4,"prompt_cache_miss_tokens":6,"prompt_tokens_details":{"cached_tokens":4}}}
        |data: [DONE]""".trimMargin()
    fun native(body: String) = read(body, Backend.DEEPSEEK, chat = false)
    verify(native(deepSeek).let { it.text == "x" && it.usage == Usage(10, 3, 4) && it.reported == null })
    verify(native(deepSeek.replace("miss_tokens\":6", "miss_tokens\":7")).usage == Usage(10, 3))
    verify(native(deepSeek.replace("cached_tokens\":4", "cached_tokens\":3")).usage == Usage(10, 3))
}

private fun longStreamChecks(verify: (Boolean) -> Unit) {
    // Thousands of small reasoning events can outweigh the final answer by several megabytes.
    val chunk = """data: {"id":"${"a".repeat(64)}","object":"chat.completion.chunk","model":"deepseek-v4-pro","choices":[{"index":0,"delta":{"role":"assistant","content":null,"reasoning_content":"x"},"finish_reason":null}]}"""
    val finish = """data: {"choices":[{"delta":{"content":"收到"},"finish_reason":"stop"}]}"""
    val receipt = """data: {"choices":[],"usage":{"prompt_tokens":983,"completion_tokens":16384}}"""
    val stream = (chunk + "\r\n\r\n").repeat(16_383) + "$finish\n\n$receipt\n\ndata: [DONE]"
    val pieces = mutableListOf<String>()
    val reply = Client.read(stream.byteInputStream(), Backend.DEEPSEEK, true) { pieces.add(it) }
    verify(reply.finished && reply.text == "收到" && pieces == listOf("收到"))
    verify(reply.usage == Usage(983, 16384))

    // Limits must still stop an oversized event, accumulated text and an endless series of keep-alives.
    fun rejected(body: String, responses: Boolean = false, emitted: Int = 0) {
        var length = 0
        val problem = runCatching {
            Client.read(body.byteInputStream(), Backend.COMPATIBLE, true, responses) { length += it.length }
        }.exceptionOrNull()
        verify(problem is ServiceProblem && problem.issue == RoundIssue.STREAM_ERROR && length == emitted)
    }
    rejected(":" + "x".repeat(4_000_000) + "\n" + finish)
    val delta = "x".repeat(1_000_000)
    rejected(("""data: {"choices":[{"delta":{"content":"$delta"}}]}""" + "\n").repeat(4) + finish, emitted = 4_000_000)
    val token = """data: {"type":"response.output_text.delta","delta":"$delta"}"""
    rejected(("$token\n").repeat(5), responses = true, emitted = 4_000_000)
    rejected((":" + " ".repeat(1022) + "\n").repeat(16_384) + finish)
}
