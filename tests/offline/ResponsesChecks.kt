package dev.luke.assistant

import com.google.gson.JsonParser
import java.net.http.HttpHeaders

suspend fun responsesChecks(verify: (Boolean) -> Unit) {
    val base = Endpoint(Backend.COMPATIBLE, Backend.COMPATIBLE.base, "gpt-5.3-codex", "chat")
    citedJsonChecks(verify, base)
    declarationChecks(verify)
    val turns = listOf(Turn("system", "Rules"), Turn("user", "Earlier"), Turn("assistant", "OK"), Turn("user", "Now"))
    val ids = listOf("gpt-5.2-pro", "gpt-5.2-pro-2025-12-11", "gpt-5.3-codex", "gpt-5.4-pro",
        "gpt-5.4-pro-2026-03-05", "gpt-5.5-pro", "gpt-5.5-pro-2026-04-23")
    for (id in ids) {
        val target = base.copy(model = id)
        verify(target.uri(true).toString() == "https://api.openai.com/v1/responses" && target.uri(false) == target.uri(true))
        val lowest = if (id == "gpt-5.3-codex") Effort.LOW else Effort.MEDIUM
        verify(target.fillEfforts.first() == lowest && Effort.NONE !in target.efforts && Effort.XHIGH in target.efforts)
        val body = JsonParser.parseString(Client.payload(target, turns, null, 234)).asJsonObject
        verify(!body["store"].asBoolean && body["stream"].asBoolean == !id.startsWith("gpt-5.5-pro") && body["model"].asString == id)
        verify(body.keySet() == setOf("model", "stream", "input", "store", "max_output_tokens"))
        verify(body["max_output_tokens"].asInt == 234)
        verify(body["input"].asJsonArray.map { it.asJsonObject["role"].asString } == listOf("developer", "user", "assistant", "user"))
        verify(body["input"].asJsonArray.map { it.asJsonObject["content"].asString } == turns.map { it.content })
        val fill = JsonParser.parseString(Client.payload(target, null, Infill("left", "right", 128))).asJsonObject
        verify(fill["max_output_tokens"].asInt == 128 && fill["reasoning"].asJsonObject["effort"].asString == lowest.name.lowercase())
        verify(fill["input"].asJsonArray.last().asJsonObject["content"].asString == """{"prefix":"left","suffix":"right"}""")
        val rates = officialTariff(target)!!.rates(100, 0)!!
        verify(rates.output.toInt() == when (id.substringBefore("-pro")) { "gpt-5.2" -> 168; "gpt-5.3-codex" -> 14; else -> 180 })
    }
    val photo = JsonParser.parseString(Client.payload(base.copy(effort = Effort.HIGH), turns, null,
        images = listOf(byteArrayOf(1,2,3)))).asJsonObject
    val parts = photo["input"].asJsonArray.last().asJsonObject["content"].asJsonArray
    verify(parts[0].asJsonObject["type"].asString == "input_text" && parts[0].asJsonObject["text"].asString == "Now")
    verify(parts[1].asJsonObject["type"].asString == "input_image" && parts[1].asJsonObject["image_url"].asString == "data:image/png;base64,AQID")
    verify(photo["reasoning"].asJsonObject["effort"].asString == "high")
    val other = base.copy(address = "https://example.org/v1")
    val router = Endpoint(Backend.OPENROUTER, Backend.OPENROUTER.base, "openai/gpt-5.3-codex", "chat")
    for (e in listOf(other, router, base.copy(model = "gpt-5.4-mini"), base.copy(model = "gpt-5.4-pro-preview"))) {
        verify(e.uri(true).path.endsWith("/chat/completions") && JsonParser.parseString(Client.payload(e, turns, null)).asJsonObject.has("messages"))
    }
    verify(other.uri(false).path == "/v1/completions" && officialTariff(other) == null)
    val menu = Catalog.openAIModels((ids + "gpt-audio-mini-2025-12-15").map { ModelInfo(it) })
    verify(menu.filter { it.canFill && it.acceptsImages == true }.map { it.id }.toSet() == ids.toSet())
    verify(menu.single { it.id.startsWith("gpt-audio") }.let { it.specialty != null && it.inputs?.contains("audio") == true })
    val audio = runCatching { Client.stream(base.copy(model = "gpt-audio"), "", turns = turns) }.exceptionOrNull()
    verify(audio is ServiceProblem && "语音" in audio.message.orEmpty())
    val models = Catalog.parse("""{"data":[{"id":"scaledown/toolcall:free"},{"id":"morph/morph-v3-fast"},
        {"id":"perplexity/sonar-deep-research"},{"id":"other/general"}]}""", Backend.OPENROUTER)
    verify(models.size == 4 && models.count { it.specialty != null } == 3)
    val auto = Config(chat = Profile(Backend.OPENROUTER, Backend.OPENROUTER.base, AUTO_MODEL))
    verify(auto.route(false, "hi", 0, false, models).model == "other/general")
    verify(auto.withModel(models.first().id, false).route(false, "hi", 0, false, models).model == models.first().id)

    // A free alias can be throttled under the upstream's canonical model ID.
    val free = router.copy(credentialId = "scope-test", model = "~vendor/latest:free")
    val headers = HttpHeaders.of(mapOf("Retry-After" to listOf("60"))) { _, _ -> true }
    val error = """{"error":{"metadata":{"raw":"vendor/v2:free is temporarily rate-limited upstream. Private details."}}}"""
    val problem = Client.limited(free, error, headers, "")
    verify(problem.status == 429 && "Private" !in problem.message.orEmpty())
    suspend fun blocked(e: Endpoint) = runCatching { Client.stream(e, "", turns) }.exceptionOrNull() as ServiceProblem
    verify(blocked(free).status == 429 && "密钥" in blocked(free.copy(model = "other")).message.orEmpty())
    Client.limited(free, """{"error":{"code":"insufficient_quota"}}""", headers, "")
    verify(blocked(free.copy(model = "other")).status == 429)

    val pieces = mutableListOf<String>()
    fun read(s: String) = Client.read(s.byteInputStream(), Backend.COMPATIBLE, chat = true, responses = true) { pieces.add(it) }
    val usage = """"usage":{"input_tokens":50,"output_tokens":12,"input_tokens_details":{"cached_tokens":30}}"""
    val events = """
        : keep-alive
        event: response.created
        data: {"type":"response.created","response":{"status":"in_progress"}}

        data: {"type":"response.reasoning_summary_text.delta","delta":"private"}
        data: {"type":"response.output_text.delta","delta":"你"}
        data: {"type":"response.output_text.delta","delta":"好"}
        data: {"type":"response.output_text.done","text":"你好"}
    """.trimIndent() + "\n"
    val full = read(events + """data: {"type":"response.completed","response":{"status":"completed",$usage}}""")
    verify(full.finished && full.text == "你好" && pieces == listOf("你","好"))
    verify(full.usage == Usage(50,12,30) && full.reported == null)
    val preamble = """
        data: {"type":"response.output_item.added","output_index":1,"item":{"type":"message","phase":"commentary"}}
        data: {"type":"response.output_text.delta","output_index":1,"delta":"{\"tools\":[{\"tool\":\"find_symbol\",\"query\":\"available\"}]}"}
        data: {"type":"response.output_item.added","output_index":3,"item":{"type":"message","phase":"commentary"}}
        data: {"type":"response.output_text.delta","output_index":3,"delta":"正在查询"}
    """.trimIndent() + "\n"
    val finalMessage = """
        data: {"type":"response.output_item.added","output_index":5,"item":{"type":"message","phase":"final_answer"}}
        data: {"type":"response.output_text.delta","output_index":5,"delta":"{\"tools\":"}
        data: {"type":"response.output_text.delta","output_index":5,"delta":"[{\"tool\":\"search_code\",\"query\":\"available\"}]}"}
    """.trimIndent() + "\n"
    val completed = """data: {"type":"response.completed","response":{"status":"completed",$usage}}"""
    pieces.clear()
    val batch = read(preamble + finalMessage + completed)
    verify(batch.text == """{"tools":[{"tool":"search_code","query":"available"}]}""")
    verify(pieces.size == 2 && pieces.joinToString("") == batch.text && batch.usage == full.usage)
    pieces.clear()
    val empty = runCatching { read(preamble + completed) }.exceptionOrNull()
    verify(empty is ServiceProblem && empty.usage == full.usage && pieces.isEmpty())
    val input = photo["input"].asJsonArray
    verify(input.map { it.asJsonObject["phase"]?.asString } == listOf(null, null, "final_answer", null))
    val partial = """data: {"type":"response.incomplete","response":{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},$usage}}"""
    verify(read(events + partial).let { !it.finished && it.finishReason == "length" && it.usage == full.usage })
    val exhausted = runCatching { read(partial) }.exceptionOrNull()
    verify(exhausted is ServiceProblem && exhausted.usage == full.usage)
    val refused = """data: {"type":"response.refusal.delta","delta":"not code"}""" + "\n" +
        """data: {"type":"response.completed","response":{"status":"completed",$usage}}"""
    pieces.clear()
    verify(runCatching { read(refused) }.exceptionOrNull() is ServiceProblem && pieces.isEmpty())
    for (suffix in listOf("", "data: [DONE]", """data: {"type":"error","message":"private"}""",
        """data: {"type":"response.failed","response":{"status":"failed","error":{"message":"private"}}}""",
        """data: {"type":"response.completed","response":{"status":"failed"}}""",
        """data: {"type":"response.output_text.delta","delta":123}""", partial.replace("max_output_tokens", "content_filter"))) {
        val failure = runCatching { read(events + suffix) }.exceptionOrNull()
        verify(failure is ServiceProblem && "private" !in failure.message.orEmpty())
    }
}

private fun citedJsonChecks(verify: (Boolean) -> Unit, codex: Endpoint) {
    val prompt = "请给出 JSON 数组，另附来源和行号"
    val turns = listOf(Turn("user", prompt))
    val mini = codex.copy(model = "gpt-5.4-mini-2026-03-17")
    for (endpoint in listOf(mini, codex)) {
        verify(CitedJson.requested(endpoint, prompt) == CitedJson.ARRAY)
        verify(CitedJson.requested(endpoint, "Return a JSON object and separately cite the file.") == CitedJson.OBJECT)
        verify(CitedJson.requested(endpoint, "解释 JSON 数组的语法") == null)
        val body = JsonParser.parseString(Client.payload(endpoint, turns, null, citedJson = true)).asJsonObject
        val format = if (endpoint.usesResponses) body["text"].asJsonObject["format"].asJsonObject
            else body["response_format"].asJsonObject
        verify(format["type"].asString == "json_schema")
        val spec = if (endpoint.usesResponses) format else format["json_schema"].asJsonObject
        verify(spec["strict"].asBoolean && spec["schema"].asJsonObject["required"].asJsonArray.single().asString == "reply")
    }
    verify(CitedJson.requested(codex.copy(address = "https://example.org"), prompt) == null)
    verify(CitedJson.requested(codex.copy(model = "gpt-5.3-codex-preview"), prompt) == null)
    val raw = """{"reply":{"json":"[0,true,null,\"中\"]","sources":["src/A.kt:4","src/A.kt:4"]}}"""
    val parsed = checkNotNull(CitedJson.packet(raw))
    verify(CitedJson.ARRAY.read(parsed)?.render(prompt) { null } == "[0,true,null,\"中\"]\n`src/A.kt:4`")
    verify(CitedJson.OBJECT.read(parsed) == null)
    val tools = """{"tools":[{"tool":"find_symbol","query":"demo","start":null,"lines":null}]}"""
    val packet = checkNotNull(CitedJson.packet("""{"reply":$tools}"""))
    verify(ToolCall.fromModel(packet["tools"].asJsonArray.single().asJsonObject) == ToolCall("find_symbol", "demo"))
    verify(CitedJson.packet("""{"reply":$tools,"edits":[]}""") == null)
    verify(CitedJson.packet("""{"reply":{"tools":[],"command":{}}}""") == null)
    verify(CitedJson.packet("""{"reply":$tools,"reply":$tools}""") == null)
    for (invalid in listOf(raw.replace("src/A.kt:4", "bad"), raw.replace("[0,", "[,"),
        raw.replace("\"src/A.kt:4\",\"src/A.kt:4\"", ""), raw.replace("\"reply\":{", "\"reply\":{\"edits\":[],"))) {
        verify(CitedJson.ARRAY.read(checkNotNull(CitedJson.packet(invalid))) == null)
    }
}

private fun declarationChecks(verify: (Boolean) -> Unit) {
    val prompt = "计算 rate(1)、rate(2)，给出 JSON 数组，另附函数声明的相对路径和行号"
    val refs = listOf("src/Rate.kt:2-3", "src/Rate.kt:3", "data/Factor.kt:1").map {
        checkNotNull(ProjectSearch.citation.matchEntire(it))
    }
    val source = mapOf("src/Rate.kt" to "// fun rate()\nfun rate(i: Int) =\n i * factor",
        "data/Factor.kt" to "val factor = 3")
    val input = JsonParser.parseString("""[3,6,"`src/Rate.kt:2-3`"]""")
    val values = CitedAnswer(input, refs)
    val unchanged = "$input\n${values.references}"
    verify(values.render(prompt, source::get) == "[3,6]\n`src/Rate.kt:2`")
    verify(input.asJsonArray.size() == 3)
    verify(values.render("列出所有参考资料", source::get) == unchanged)
    verify(values.render("$prompt 和所有调用点", source::get) == unchanged)
    verify(values.render(prompt + " / tax(3)", source::get) == unchanged)
    verify(values.render(prompt) { null } == unchanged)
    verify(values.render(prompt) { if (it.endsWith("Factor.kt")) "fun rate() = 4" else source[it] } == unchanged)
    val literal = CitedAnswer(JsonParser.parseString("""["`src/Rate.kt:3`",6]"""), refs)
    verify(literal.render(prompt, source::get) == "[\"`src/Rate.kt:3`\",6]\n`src/Rate.kt:2`")
}
