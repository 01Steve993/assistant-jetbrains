package dev.luke.assistant

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject

// Synthetic traffic only. No client transport, project reads, tool execution or model-generated reasoning.
private val codec = Gson()
private val turns = listOf(Turn("user", "Locate the stock rollback check."))
private const val receipt = """data: {"choices":[],"usage":{"prompt_tokens":80,"completion_tokens":8,"prompt_cache_hit_tokens":64,"prompt_cache_miss_tokens":16}}"""
private const val done = "data: [DONE]"
private const val marker = "opaque-test-marker"
private const val finish = """data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}"""

private class Sample(val name: String, val fields: String = "") {
    val arguments = "{$fields}"
    val flat = """{"tool":${codec.toJson(name)}${if (fields.isEmpty()) "" else ",$fields"}}"""
}

private fun event(fields: String) =
    """data: {"choices":[{"index":0,"delta":{$fields},"finish_reason":null}]}"""

private fun stream(calls: List<Sample>, thinking: Boolean = false, prefix: String = "call") = buildList {
    if (thinking) {
        add(event(""""reasoning_content":"opaque-""""))
        add(event(""""reasoning_content":"test-marker-$prefix""""))
    }
    for ((i, sample) in calls.withIndex()) {
        val args = codec.toJson(sample.arguments.take(sample.arguments.length / 2))
        val name = codec.toJson(sample.name)
        add(event(""""tool_calls":[{"index":$i,"id":"$prefix-$i","type":"function","function":{"name":$name,"arguments":$args}}]"""))
    }
    for (i in calls.indices.reversed()) {
        val args = calls[i].arguments
        add(event(""""tool_calls":[{"index":$i,"function":{"arguments":${codec.toJson(args.drop(args.length / 2))}}}]"""))
    }
    add(finish)
    add(receipt)
    add(done)
}

private fun readStream(lines: List<String>) =
    Client.read(lines.joinToString("\n\n").byteInputStream(), Backend.DEEPSEEK, chat = true) {}

private fun jsonContent(text: String): String {
    val reply = readStream(listOf(event(""""content":${codec.toJson(text)}"""),
        finish.replace("tool_calls", "stop"), receipt, done))
    check(reply.finished && reply.usage == Usage(80, 8, 64))
    return reply.text
}

private fun jsonBatch(calls: List<Sample>): List<ToolCall> {
    val text = calls.joinToString(",", """{"tools":[""", "]}") { it.flat }
    val packet = requireNotNull(actionObject(jsonContent(text), proposals = false))
    val tools = packet.getAsJsonArray("tools")
    require(packet.size() == 1 && tools.size() in 1..5)
    return tools.map { ToolCall.fromModel(it.asJsonObject) }
}

internal suspend fun deepSeekToolChecks(verify: (Boolean) -> Unit) {
    val root = Sample("list_files")
    val rank = Sample("find_references", """"identifier":"rank"""")
    val stock = Sample("read_file", """"path":"stock.py","start":"4","lines":"9"""")
    val read = Sample("read_file", """"query":"stock.py"""")
    val search = Sample("search_code", """"query":"数量 \"stock\""""")
    val valid = listOf(
        listOf(root) to listOf(ToolCall("list_files", "")),
        listOf(stock) to listOf(ToolCall("read_file", "stock.py", 4, 9)),
        listOf(rank, read) to listOf(ToolCall("find_references", "rank"), ToolCall("read_file", "stock.py")),
        listOf(Sample("find_symbol", """"query":"tax""""), search) to
            listOf(ToolCall("find_symbol", "tax"), ToolCall("search_code", "数量 \"stock\"")),
        listOf(root, Sample("search_files", """"query":"ttl""""), read, rank, stock) to
            listOf(ToolCall("list_files", ""), ToolCall("search_files", "ttl"), ToolCall("read_file", "stock.py"),
                ToolCall("find_references", "rank"), ToolCall("read_file", "stock.py", 4, 9))
    )
    val invalid = listOf(
        emptyList(), List(6) { root }, listOf(read, Sample("terminal", """"query":"x"""")),
        listOf(stock, Sample("read_file", """"path":"stock.py","query":"other.py"""")),
        listOf(Sample("find_references", """"identifier":4""")),
        listOf(Sample("find_symbol", """"arguments":{"query":"rank"}""")),
        listOf(Sample("search_files", """"query":"ttl","start":1""")),
        listOf(Sample("read_file", """"query":"tax.py","lines":251""")),
        listOf(Sample("read_file", """"query":"tax.py","start":"0"""")),
        listOf(Sample("read_file", """"query":"../fixture.py"""")),
        listOf(Sample("read_file", """"query":"x","query":"y"""")),
        listOf(Sample("read_file", """"query":"x","tool":"list_files"""")),
        listOf(Sample("read_file", """"query":""")),
        listOf(Sample("read_file", """"query":"${"x".repeat(513)}"""")),
        listOf(Sample("list_files", """"edits":[]"""))
    )
    for ((calls, expected) in valid) {
        verify(jsonBatch(calls) == expected)
        verify(nativeBatch(stream(calls).asSequence()).calls == expected)
    }
    for (calls in invalid) {
        verify(rejected { jsonBatch(calls) })
        verify(rejected { nativeBatch(stream(calls).asSequence()) })
    }
    val batch = stream(listOf(stock, rank), thinking = true)
    fragmentChecks(batch, verify)
    followUpChecks(listOf(stock, rank), verify)
    receiptChecks(batch, verify)
    proposalChecks(read, verify)
    println("DeepSeek synthetic tool batches per format (JSON and native) accepted ${valid.size}, rejected ${invalid.size}")
}

private fun rejected(check: () -> Unit): Boolean = try {
    check()
    false
} catch (_: IllegalArgumentException) { true }
  catch (_: ServiceProblem) { true }

// A test oracle for the documented first and continuation chunks. Keep limits local to the experiment.
private class Pending(val id: String, val name: String, val arguments: StringBuilder = StringBuilder())
private class Batch(val calls: List<ToolCall>, val assistant: JsonObject) {
    fun appendTo(request: JsonObject, results: List<Pair<String, String>>) {
        val thinking = request.getAsJsonObject("thinking").string("type") == "enabled"
        require(thinking == assistant.has("reasoning_content"))
        val ids = assistant.getAsJsonArray("tool_calls").map { it.asJsonObject["id"].asString }
        val byId = results.toMap()
        require(results.size == ids.size && byId.keys == ids.toSet())
        val messages = request.getAsJsonArray("messages")
        messages.add(assistant)
        for (id in ids) messages.add(codec.toJsonTree(mapOf("role" to "tool", "tool_call_id" to id, "content" to byId.getValue(id))))
    }
}

private fun JsonObject.string(name: String): String? {
    val v = get(name)?.takeUnless { it.isJsonNull } ?: return null
    require(v.isJsonPrimitive && v.asJsonPrimitive.isString)
    return v.asString
}

private fun nativeBatch(events: Sequence<String>): Batch {
    val pending = sortedMapOf<Int, Pending>()
    val reasoning = StringBuilder()
    val content = StringBuilder()
    var finished = false
    var received = false
    var end = false
    var size = 0
    for ((n, line) in events.withIndex()) {
        require(!end && n < 512 && line.length <= 32768 && line.startsWith("data: "))
        size += line.length
        require(size <= 131072)
        if (line == done) {
            end = true
            continue
        }
        val frame = requireNotNull(strictPacket(line.removePrefix("data: "))?.takeIf { it.isJsonObject }?.asJsonObject)
        require(!frame.has("error") && frame["choices"]?.isJsonArray == true)
        val choices = frame.getAsJsonArray("choices")
        if (choices.isEmpty) {
            require(finished && !received && frame["usage"]?.isJsonObject == true)
            received = true
            continue
        }
        require(!finished && choices.size() == 1 && choices[0].isJsonObject)
        val choice = choices[0].asJsonObject
        require(choice["index"].toString() == "0" && choice["delta"]?.isJsonObject == true)
        val delta = choice.getAsJsonObject("delta")
        require(delta.string("role") in listOf(null, "assistant") && delta.string("refusal") == null && !delta.has("server_tool_calls"))
        delta.string("reasoning_content")?.let { reasoning.append(it) }
        delta.string("content")?.let { content.append(it) }
        val fragments = delta["tool_calls"]?.takeUnless { it.isJsonNull }
        require(fragments == null || fragments.isJsonArray)
        for (fragment in fragments?.asJsonArray ?: JsonArray()) {
            require(fragment.isJsonObject)
            val item = fragment.asJsonObject
            val index = requireNotNull(item["index"].toString().toIntOrNull()?.takeIf { it in 0..4 })
            require(item["function"]?.isJsonObject == true)
            val function = item.getAsJsonObject("function")
            val call = pending[index]
            if (call == null) {
                val id = requireNotNull(item.string("id"))
                require(id.isNotBlank() && id.length <= 128 && id.none(Char::isISOControl) && pending.values.none { it.id == id })
                require(item.string("type") == "function")
                val name = requireNotNull(function.string("name")?.takeIf { it in ToolCall.names })
                pending[index] = Pending(id, name)
            } else require(item.string("id") == null && item.string("type") == null && function.string("name") == null)
            val part = function.string("arguments")
            require(call == null || part != null)
            val args = pending.getValue(index).arguments
            require(args.length + part.orEmpty().length <= 4096)
            args.append(part.orEmpty())
        }
        val reason = choice.string("finish_reason")
        require(reason == null || reason == "tool_calls")
        finished = reason != null
    }
    require(end && finished && pending.isNotEmpty() && pending.lastKey() + 1 == pending.size)
    val calls = pending.values.map {
        val args = requireNotNull(strictPacket(it.arguments.toString())?.takeIf { a -> a.isJsonObject }?.asJsonObject)
        require(!args.has("tool"))
        args.addProperty("tool", it.name)
        ToolCall.fromModel(args)
    }
    val assistant = JsonObject().apply {
        addProperty("role", "assistant")
        addProperty("content", content.toString().ifEmpty { null })
        if (reasoning.isNotEmpty()) addProperty("reasoning_content", reasoning.toString())
        add("tool_calls", codec.toJsonTree(pending.values.map {
            mapOf("id" to it.id, "type" to "function", "function" to mapOf("name" to it.name, "arguments" to it.arguments.toString()))
        }))
    }
    return Batch(calls, assistant)
}

private fun fragmentChecks(batch: List<String>, verify: (Boolean) -> Unit) {
    fun modified(old: String, new: String) = batch.map { it.replace(old, new) }.also { check(it != batch) }
    for (bad in listOf(
        batch.dropLast(1), batch - finish, batch + finish, batch + done, batch + receipt,
        batch.drop(3), batch.take(4) + batch.drop(5), batch.take(3) + batch.drop(2),
        modified("call-1", "call-0"), modified("call-1", ""), modified("call-1", "x".repeat(129)),
        modified(""""index":1""", """"index":2"""), modified(""""index":1""", """"index":5"""),
        modified(""""index":1""", """"index":"1""""), modified(""""type":"function"""", """"type":"command""""),
        modified(""""finish_reason":"tool_calls"""", """"finish_reason":"length""""),
        modified(""""finish_reason":"tool_calls"""", """"finish_reason":"stop""""),
        modified(""""finish_reason":"tool_calls"""", """"finish_reason":"content_filter""""),
        modified(""""id":"call-0",""", ""), modified(""""arguments":"""", """"arguments":null,"ignored":""""),
        listOf(event(""""role":"tool"""")) + batch, listOf(event(""""refusal":"blocked"""")) + batch, listOf("data: {}") + batch,
        listOf("""data: {"error":{}}""") + batch, batch.dropLast(1) + receipt + done
    )) verify(rejected { nativeBatch(bad.asSequence()) })
    // The first fragment fits. Reject as soon as the cumulative cap is crossed, before consuming another event.
    var consumed = 0
    val chunk = event(""""tool_calls":[{"index":0,"function":{"arguments":"${"a".repeat(2048)}"}}]""")
    val oversized = sequenceOf(batch[2], chunk, chunk, finish, done).onEach { consumed++ }
    verify(rejected { nativeBatch(oversized) } && consumed == 3)
    consumed = 0
    verify(rejected { nativeBatch(generateSequence { event("").also { consumed++ } }) } && consumed == 513)
}

private fun toolRequest(endpoint: Endpoint, info: ModelInfo): JsonObject {
    require(endpoint.backend == Backend.DEEPSEEK && info.id == endpoint.model)
    require(endpoint.model in setOf("deepseek-flash", "deepseek-v4-pro") && info.parameters?.contains("tools") == true)
    require(endpoint.effort in endpoint.efforts)
    val payload = Client.payload(endpoint, turns, null, info = info)
    val request = requireNotNull(strictPacket(payload)).asJsonObject
    request.add("tools", codec.toJsonTree(ToolCall.names.map { name ->
        val properties = linkedMapOf("query" to mapOf("type" to "string"))
        if (name == "read_file") for (key in listOf("start", "lines")) properties[key] = mapOf("type" to "integer")
        val parameters = mapOf("type" to "object", "properties" to properties, "additionalProperties" to false,
            "required" to if (name == "list_files") emptyList() else listOf("query"))
        mapOf("type" to "function", "function" to mapOf("name" to name, "parameters" to parameters))
    }))
    return request
}

private fun followUpChecks(samples: List<Sample>, verify: (Boolean) -> Unit) {
    val catalog = Catalog.parse("""{"data":[{"id":"deepseek-flash"},{"id":"deepseek-v4-pro"},{"id":"unknown"}]}""", Backend.DEEPSEEK)
    val base = Endpoint(Backend.DEEPSEEK, Backend.DEEPSEEK.base, "deepseek-flash", "test")
    for (info in catalog.take(2)) for (level in listOf(Effort.NONE, Effort.LOW, Effort.HIGH, Effort.MAX)) {
        val endpoint = base.copy(model = info.id, effort = level)
        val json = Client.payload(endpoint, turns, null, info = info)
        val request = toolRequest(endpoint, info)
        verify(!json.contains("\"tools\"") && request.getAsJsonArray("tools").size() == ToolCall.names.size)
        verify(request.getAsJsonObject("thinking").string("type") == if (level == Effort.NONE) "disabled" else "enabled")
        verify(request.string("reasoning_effort") == level.takeUnless { it == Effort.NONE }?.name?.lowercase())
        val messages = request.getAsJsonArray("messages")
        repeat(2) { round ->
            val prefix = "batch-$round"
            val batch = nativeBatch(stream(samples, endpoint.thinking, prefix).asSequence())
            val first = "$prefix-0" to "one"
            val second = "$prefix-1" to "two"
            val before = messages.size()
            val wrongMode = nativeBatch(stream(samples, !endpoint.thinking, prefix).asSequence())
            verify(rejected { wrongMode.appendTo(request, listOf(first, second)) } && messages.size() == before)
            for (bad in listOf(listOf(first), listOf(first, first), listOf(first, second, first), listOf(first, "other" to "two")))
                verify(rejected { batch.appendTo(request, bad) } && messages.size() == before)
            batch.appendTo(request, listOf(second, first))
        }
        val sent = requireNotNull(strictPacket(request.toString())).asJsonObject.getAsJsonArray("messages")
        for (round in 0..1) {
            val index = 1 + 3 * round
            val assistant = sent[index].asJsonObject
            verify(assistant.string("role") == "assistant" && assistant["content"].isJsonNull)
            verify(assistant.string("reasoning_content") == "$marker-batch-$round".takeIf { endpoint.thinking })
            for ((i, sample) in samples.withIndex()) {
                val call = assistant.getAsJsonArray("tool_calls")[i].asJsonObject
                val function = call.getAsJsonObject("function")
                verify(function.string("name") == sample.name && function.string("arguments") == sample.arguments)
                val result = sent[index + i + 1].asJsonObject
                verify(result.string("role") == "tool" && result.string("tool_call_id") == call.string("id") &&
                    call.string("id") == "batch-$round-$i" && result.string("content") == listOf("one", "two")[i])
            }
        }
    }
    val known = catalog.first()
    verify(rejected { toolRequest(base.copy(model = "unknown"), catalog.last().copy(parameters = setOf("tools"))) })
    verify(rejected { toolRequest(base, catalog[1]) })
    verify(rejected { toolRequest(base, known.copy(parameters = emptySet())) })
    verify(rejected { toolRequest(base.copy(effort = Effort.MEDIUM), known) })
    verify(rejected { toolRequest(base.copy(effort = Effort.HIGH), known.copy(effortLevels = listOf(Effort.NONE))) })
}

private suspend fun receiptChecks(native: List<String>, verify: (Boolean) -> Unit) {
    val content = event(""""content":"{\"tools\":[{\"tool\":\"list_files\"}]}"""")
    val json = listOf(event(""""reasoning_content":"$marker""""), content, finish.replace("tool_calls", "stop"), receipt, done)
    val current = runCatching { readStream(native) }.exceptionOrNull()
    verify(current is ServiceProblem && current.issue == RoundIssue.EMPTY_RESPONSE && current.usage == Usage(80, 8, 64))
    val mixed = listOf(event(""""content":"Checking."""")) + native
    verify(nativeBatch(mixed.asSequence()).assistant.string("content") == "Checking.")
    val inconsistent = mixed.map { it.replace("miss_tokens\":16", "miss_tokens\":17") }
    verify(readStream(inconsistent).usage == Usage(80, 8))
    for (lines in listOf(json, mixed)) for (measured in listOf(true, false)) {
        val budget = RequestBudget("1".toBigDecimal(), "USD")
        val trace = TaskTrace(Effort.HIGH, budget)
        trace.tariff = Tariff("USD", "fixture") { _, _ ->
            TokenRates("1".toBigDecimal(), "2".toBigDecimal(), "0.25".toBigDecimal())
        }
        val reply = trace.request(turns, 64) { readStream(if (measured) lines else lines - receipt) }
        val metrics = trace.finish()
        val next = Client.payload(Config().target(true), turns + Turn("assistant", reply.text), null)
        verify(marker !in reply.text && marker !in codec.toJson(metrics) && marker !in next)
        if (measured) {
            verify(reply.usage == Usage(80, 8, 64) && metrics.cachedInput == 64L && metrics.cacheFraction == 0.8)
            verify(metrics.cost?.compareTo("0.000048".toBigDecimal()) == 0 && budget.spent == metrics.cost)
        } else {
            verify(reply.usage == null && metrics.cost == null && budget.stopped == "cost_unknown")
            verify(budget.reserve(turns, 64, trace.tariff) == null)
        }
    }
}

// Both paths still return edit proposals as JSON. A valid retrieval cannot fix a malformed final proposal.
private fun proposalChecks(read: Sample, verify: (Boolean) -> Unit) {
    val requested = listOf(read)
    val json = jsonBatch(requested)
    val native = nativeBatch(stream(requested).asSequence()).calls
    verify(json == native && json.single().name == "read_file")
    val file = Editable("F1", json.single().query, "rollback()")
    val valid = """{"edits":[{"id":"F1","before":"rollback()","after":"restore()"}]}"""
    verify(Edits.parse(jsonContent(valid), listOf(file)) == mapOf("F1" to "restore()"))
    for (bad in listOf(valid.dropLast(1), """{"edits":{}}""", valid.replace("F1", "F2"), valid.replace("rollback", "missing")))
        verify(rejected { Edits.parse(jsonContent(bad), listOf(file)) })
}
