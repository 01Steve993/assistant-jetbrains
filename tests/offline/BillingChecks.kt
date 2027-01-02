package dev.luke.assistant

import com.google.gson.JsonParser
import java.time.Instant

suspend fun billingChecks(verify: (Boolean) -> Unit) {
    fun endpoint(backend: Backend, name: String) = Endpoint(backend, backend.base, name, "chat")
    val ali = endpoint(Backend.BAILIAN, "qwen-example")
    val router = endpoint(Backend.OPENROUTER, "openai/gpt-5.4-mini")
    verify(ali.modelsUri().toString() == "https://dashscope.aliyuncs.com/api/v1/models")
    verify(ali.uri(true).path == "/compatible-mode/v1/chat/completions")
    val workspace = ali.copy(address = "https://ws-123.cn-beijing.maas.aliyuncs.com/compatible-mode/v1")
    verify(workspace.modelsUri().host == "ws-123.cn-beijing.maas.aliyuncs.com" && workspace.keyId != ali.keyId)
    verify(router.modelsUri().toString() == "https://openrouter.ai/api/v1/models/user")
    verify(runCatching { Catalog.list(router, "  ") }.exceptionOrNull()?.message == "请填写 API Key。")
    verify(router.uri(true).path == "/api/v1/chat/completions")
    for (e in listOf(ali, router)) {
        if (e == ali) verify(runCatching { e.uri(false) }.isFailure) else verify(e.uri(false) == e.uri(true))
        verify(runCatching { e.copy(address = "https://other.example/compatible-mode/v1").modelsUri() }.isFailure)
        verify(runCatching { Client.stream(e, "", turns = listOf(Turn("user", "hi"))) }.exceptionOrNull() is ServiceProblem)
        verify(officialTariff(e) == null)
    }
    verify(runCatching { Catalog.list(ali, "sk-sp-synthetic") }.exceptionOrNull() is ServiceProblem)
    fun payload(e: Endpoint) = JsonParser.parseString(Client.payload(e, listOf(Turn("user", "ok")), null)).asJsonObject
    verify(payload(ali)["stream_options"].asJsonObject["include_usage"].asBoolean)
    val reasoning = payload(router.copy(effort = Effort.HIGH))
    verify(!reasoning.has("stream_options") && !reasoning.has("reasoning_effort"))
    verify(reasoning["reasoning"].asJsonObject["effort"].asString == "high")
    fun band(range: String, price: String) = """{"range_name":"$range","prices":[
        {"type":"input_token","price":"$price","price_unit":"每百万tokens","time_band":"standard"},
        {"type":"output_token","price":"5","price_unit":"每百万 tokens","time_band":"standard"}]}"""
    val low = band("0<Input<=32k", "1")
    val high = band("32k<Input<=128k", "2")
    val peakEntries = low.substringAfter("\"prices\":[").substringBeforeLast("]")
    val peak = peakEntries.replace("standard", "peak")
    val quiet = peakEntries.replace("standard", "off_peak").replace("\"price\":\"1\"", "\"price\":\"0.5\"")
    val times = checkNotNull(bailianTariff(JsonParser.parseString("""[{"range_name":"Default","prices":[$peak,$quiet]}]""")))
    verify(times.rates(42, Instant.parse("2026-12-28T01:00:00Z").toEpochMilli())?.input == "1".toBigDecimal())
    verify(times.rates(42, Instant.parse("2026-12-28T14:00:00Z").toEpochMilli())?.input == "0.5".toBigDecimal())
    val page = """{"success":true,"output":{"total":1,"page_no":1,"page_size":50,"models":[
        {"name":"Qwen","model":"qwen-example","prices":[$low,$high]}]}}"""
    fun parseAli(raw: String) = Catalog.parse(raw, Backend.BAILIAN).single()
    val model = parseAli(page)
    verify(model.id == "qwen-example" && model.fim == false && model.name == "Qwen")
    val tariff = checkNotNull(model.tariff)
    verify(tariff.currency == "CNY" && tariff.rates(32_000, 0)?.input?.toInt() == 1)
    verify(tariff.estimate(Usage(32_001, 0), 0)?.amount?.compareTo("0.064002".toBigDecimal()) == 0)
    verify(tariff.rates(128_000, 0)?.input?.toInt() == 2 && tariff.rates(128_001, 0) == null)
    val million = checkNotNull(parseAli(page.replace("128k", "1M")).tariff)
    verify(million.rates(1_000_000, 0)?.input?.toInt() == 2 && million.rates(1_000_001, 0) == null)
    verify(tariff.estimate(Usage(600, 30), 0)?.amount?.compareTo("0.00075".toBigDecimal()) == 0)
    verify(parseAli(page.replace("standard", "unrecognized")).tariff == null)
    verify(parseAli(page.replace("每百万tokens", "每次")).tariff == null)
    verify(parseAli(page.replace("32k<Input<=128k", "Default")).tariff?.rates(10, 0) == null)
    verify(runCatching { parseAli(page.replace("true", "false")) }.exceptionOrNull() is ServiceProblem)
    val json = """{"data":[{"id":"dev/model","pricing":{"prompt":"0.000001","completion":"2e-6",
        "input_cache_read":"0.0000001","overrides":[{"min_prompt_tokens":1000,"prompt":"0.000003"}]}},
        {"id":"audio","architecture":{"output_modalities":["audio"]}}]}"""
    fun parseRouter(raw: String) = Catalog.parse(raw, Backend.OPENROUTER).single().tariff
    val open = checkNotNull(parseRouter(json))
    verify(open.currency == "USD" && open.rates(999, 0)?.input?.toInt() == 1)
    verify(open.rates(1000, 0)?.input?.toInt() == 1 && open.rates(1001, 0)?.input?.toInt() == 3)
    verify(open.estimate(Usage(100, 10, 50), 0)!!.amount.compareTo("0.000075".toBigDecimal()) == 0)
    verify(open.estimate(Usage(100, 10), 0) == null)
    verify(parseRouter(json.replace("min_prompt_tokens", "new_rule")) == null)
    verify(parseRouter(json.replace("0.000001", "-1")) == null)
    val timed = checkNotNull(openRouterTariff(JsonParser.parseString("""{"prompt":"1e-6","completion":"5e-6",
        "overrides":[{"utc_start":1500,"utc_end":100,"prompt":"2e-6"},{"utc_start":100,"utc_end":1500,"prompt":"3e-6"}]}""")))
    verify(timed.rates(5, 0)?.input?.toInt() == 2 && timed.rates(5, 3600000)?.input?.toInt() == 3)
    fun response(cost: String, backend: Backend = Backend.OPENROUTER): Reply {
        val sse = """data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}
            |data: {"choices":[],"usage":{"cost":$cost,"prompt_tokens":100,"completion_tokens":5}}
            |data: [DONE]
        """.trimMargin()
        return Client.read(sse.byteInputStream(), backend, true) {}
    }
    verify(response("0.00072").reported == Charge("0.00072".toBigDecimal(), "USD", "reported"))
    verify(response("0").reported?.amount?.signum() == 0)
    verify(response("-1").reported == null && response("null").reported == null)
    verify(response("1.1", Backend.COMPATIBLE).reported == null)
    for ((failure, expected) in listOf(
        """"error":{"message":"PRIVATE_FIXTURE"}""" to RoundIssue.STREAM_ERROR,
        """"choices":[{"delta":{},"finish_reason":"stop"}]""" to RoundIssue.EMPTY_RESPONSE,
        """"choices":[]""" to RoundIssue.STREAM_INCOMPLETE,
        """"choices":[{"delta":{},"finish_reason":"length"}]""" to RoundIssue.OUTPUT_LIMIT
    )) {
        val event = """data: {$failure,"usage":{"prompt_tokens":42,"completion_tokens":5,"cost":0.00072}}"""
        val trace = TaskTrace(Effort.DEFAULT, null)
        val error = runCatching {
            trace.request(emptyList(), 2048) { Client.read(event.byteInputStream(), Backend.OPENROUTER, true) {} }
        }.exceptionOrNull()
        verify(error is ServiceProblem && error.usage == Usage(42, 5) && "PRIVATE_FIXTURE" !in error.message.orEmpty() &&
            error.reported == Charge("0.00072".toBigDecimal(), "USD", "reported"))
        val metrics = trace.finish()
        verify(metrics.traces.single().issue == expected && metrics.cost == "0.00072".toBigDecimal())
        verify("PRIVATE_FIXTURE" !in metrics.toString())
    }
    val ds = checkNotNull(officialTariff(endpoint(Backend.DEEPSEEK, "deepseek-flash")))
    fun price(iso: String) = ds.rates(100, Instant.parse(iso).toEpochMilli())?.input
    verify(price("2026-12-28T01:00:00Z") == "0.30".toBigDecimal())
    verify(price("2026-12-28T04:00:00Z") == "0.15".toBigDecimal())
    verify(price("2026-12-27T08:00:00Z") == "0.15".toBigDecimal())
    verify(price("2027-01-01T08:00:00Z") == "0.15".toBigDecimal())
    val gpt = endpoint(Backend.COMPATIBLE, "gpt-5.4-mini")
    verify(officialTariff(gpt)?.rates(128, 0)?.input == "0.75".toBigDecimal())
    verify(officialTariff(gpt.copy(address = "https://custom.test/v1")) == null)
    val budget = RequestBudget("1".toBigDecimal(), "USD")
    val turns = listOf(Turn("user", "ok"))
    val hold = checkNotNull(budget.reserve(turns, 4000, open))
    val shared = RequestBudget(hold + hold, "USD")
    verify(shared.reserve(turns, 4000, open) == hold)
    verify(shared.reserve(turns, 4000, open) == hold)
    verify(shared.reserve(turns, 4000, open) == null && shared.stopped == "budget_limit")
    shared.record(hold, Charge(hold, "USD", "reported"))
    shared.record(hold, null)
    verify(shared.spent == hold && shared.stopped == "cost_unknown")
    budget.record(hold, Charge("0.99999".toBigDecimal(), "USD", "reported"))
    verify(budget.reserve(turns, 4000, open) == null && budget.stopped == "budget_limit")
    val missing = RequestBudget("1".toBigDecimal(), "USD")
    missing.record(checkNotNull(missing.reserve(turns, 4000, open)), null)
    verify(missing.stopped == "cost_unknown" && missing.reserve(turns, 4000, open) == null)
    verify(RequestBudget("1".toBigDecimal(), "CNY").reserve(turns, 100, open) == null)
    verify(RequestBudget("1".toBigDecimal(), "USD").reserve(turns, 100, null) == null)
}
