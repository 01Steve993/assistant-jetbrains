package dev.luke.assistant

import com.google.gson.JsonParser

fun agentChecks(verify: (Boolean) -> Unit) {
    val base = Config().withEffort(Effort.LOW)
    val mode = base.withModel("deepseek-v4-pro", true).withEffort(Effort.MAX, true)
    verify(mode.forMode(false) == base.target(true) && mode.target(false) == base.target(false))
    verify(mode.forMode(true).model == "deepseek-v4-pro" && mode.forMode(true).effort == Effort.MAX)
    val split = base.withEffort(Effort.HIGH, true)
    verify(split.forMode(false).effort == Effort.LOW && split.forMode(true).effort == Effort.HIGH)
    val priced = mode.withPrice(mode.forMode(true), PriceFields("1", "10", "0.1"))
    verify(priced.priceFor(mode.forMode(true))?.rates()?.output == "10".toBigDecimal())
    verify(priced.priceFor(mode.target(true)) == null)
    val other = priced.copy(chat = Profile(Backend.COMPATIBLE, "https://example.org/v1", "deepseek-v4-pro"))
    verify(other.forMode(true) == other.forMode(false) && other.priceFor(other.forMode(true)) == null)
    for (bad in listOf("-1", "+3", "1e3", "NaN", "1.000000001", "1,90", "", " ")) {
        verify(PriceFields(bad, "1").rates() == null && PriceFields("1", bad).rates() == null)
    }
    verify(PriceFields("0", "2").rates() != null)
    fun call(s: String) = ToolCall.parse(JsonParser.parseString(s).asJsonObject)
    verify(call("""{"tool":"read_file","query":"a.py"}""") ==
        call("""{"query":"a.py","lines":100,"start":1,"tool":"read_file"}"""))
    verify(runCatching { call("""{"tool":"read_file","query":"a.py","start":0}""") }.isFailure)
    verify(runCatching { call("""{"tool":"search_code","query":"x","start":3}""") }.isFailure)
    verify(runCatching { call("""{"tool":"read_file","query":"a.py","lines":"3"}""") }.isFailure)
    verify(runCatching { call("""{"tool":"list_files","path":"src"}""") }.isFailure)
    val r = RoundTrace(10, 100, 40, Usage(11, 5), true, mutableListOf(ToolTrace("search_code", 112, 3, true)))
    val metrics = TaskMetrics("completed", Effort.NONE, 1000, 125, 50, 1, 1, 0, 11, 5, null, listOf(r))
    val export = JsonParser.parseString(metrics.otlpJson(false)).asJsonObject["resourceSpans"].asJsonArray.single()
        .asJsonObject["scopeSpans"].asJsonArray.single().asJsonObject["spans"].asJsonArray.map { it.asJsonObject }
    verify(export.map { it["name"].asString } == listOf("agent.ask", "agent.round", "model.request", "tool.search_code"))
    verify(export.map { it["traceId"] }.distinct().single().asString.matches(Regex("[0-9a-f]{32}")))
    verify(export[1]["parentSpanId"] == export[0]["spanId"])
    verify(export.drop(2).all { it["parentSpanId"] == export[1]["spanId"] })
    verify(export[2]["startTimeUnixNano"].asJsonPrimitive.isString && export[2]["startTimeUnixNano"].asLong == 1010000000L)
}
