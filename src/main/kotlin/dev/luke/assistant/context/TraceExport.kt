package dev.luke.assistant

import com.google.gson.Gson
import java.util.UUID

// OTLP/JSON uses hexadecimal IDs and decimal strings for 64-bit integers.
fun TaskMetrics.otlpJson(editing: Boolean): String {
    fun id() = UUID.randomUUID().toString().replace("-", "")
    val trace = id()
    val spans = mutableListOf<Map<String, Any>>()
    fun instant(ms: Long) = ((startedAtMs + ms) * 1_000_000L).toString()
    fun attribute(key: String, value: Any) = mapOf("key" to key, "value" to when (value) {
        is Int, is Long -> mapOf("intValue" to value.toString())
        is Boolean -> mapOf("boolValue" to value)
        else -> mapOf("stringValue" to value.toString())
    })
    fun span(name: String, parent: String?, start: Long, duration: Long, ok: Boolean,
             attributes: Map<String, Any?> = emptyMap()): String {
        val spanId = id().take(16)
        val span = mutableMapOf<String, Any>(
            "traceId" to trace, "spanId" to spanId, "name" to name, "kind" to if (name == "model.request") 3 else 1,
            "startTimeUnixNano" to instant(start), "endTimeUnixNano" to instant(start + duration),
            "status" to mapOf("code" to if (ok) 1 else 2),
            "attributes" to attributes.mapNotNull { (key, value) -> value?.let { attribute(key, it) } }
        )
        if (parent != null) span["parentSpanId"] = parent
        spans += span
        return spanId
    }

    val lastCheck = checks.orEmpty().maxOfOrNull { it.offsetMs + it.elapsedMs } ?: 0L
    val root = span(if (editing) "agent.edit" else "agent.ask", null, 0, maxOf(durationMs, lastCheck),
        outcome in setOf("completed", "proposed", "no_edits"), mapOf(
            "codetwill.outcome" to outcome, "codetwill.effort" to effort.name,
            "codetwill.prepare_ms" to prepareMs, "codetwill.parse_ms" to parseMs, "codetwill.render_ms" to renderMs,
            "codetwill.plan_wait_ms" to planWaitMs, "codetwill.first_visible_ms" to firstVisibleMs, "codetwill.risk" to risk?.name,
            "codetwill.first_token_ms" to firstTokenMs, "codetwill.duplicates" to duplicates,
            "gen_ai.usage.cache_read.input_tokens" to cachedInput,
            "codetwill.cache_read_savings" to cacheSavings?.toPlainString(),
            "codetwill.cost" to cost?.toPlainString(), "codetwill.currency" to cost?.let { currency ?: "USD" },
            "codetwill.cost_source" to costSource
        ))
    for (check in checks.orEmpty()) {
        span("agent.check", root, check.offsetMs, check.elapsedMs,
            check.state in setOf(CheckState.PASSED, CheckState.COMPLETED, CheckState.COMPILED), mapOf(
                "codetwill.state" to check.state.name, "codetwill.site" to check.site.name,
                "codetwill.check_kind" to check.kind.name, "codetwill.approval_ms" to check.approvalMs,
                "codetwill.tests" to check.tests, "codetwill.exit" to check.exitCode))
    }
    for ((i, r) in traces.withIndex()) {
        val start = minOf(r.offsetMs, r.tools.firstOrNull()?.offsetMs ?: r.offsetMs)
        val end = maxOf(r.offsetMs + r.durationMs, r.tools.lastOrNull()?.let { it.offsetMs + it.durationMs } ?: 0L)
        val group = span("agent.round", root, start, end - start, r.finished && r.issue == null && r.tools.all { it.succeeded },
            mapOf("codetwill.round" to i + 1, "codetwill.issue" to r.issue?.name))
        span("model.request", group, r.offsetMs, r.durationMs, r.finished, mapOf(
            "codetwill.purpose" to r.kind?.name, "codetwill.local_repairs" to r.repairs?.values?.sum(),
            "codetwill.first_token_ms" to r.firstTokenMs, "codetwill.upgrade" to r.upgrade?.name,
            "codetwill.upgrade_eligible" to r.upgradeEligible,
            "codetwill.effort" to r.effort?.name, "codetwill.cost" to r.charge?.amount?.toPlainString(),
            "codetwill.currency" to r.charge?.currency, "codetwill.cost_source" to r.charge?.source,
            "gen_ai.request.max_tokens" to r.outputLimit,
            "gen_ai.usage.input_tokens" to r.usage?.input, "gen_ai.usage.output_tokens" to r.usage?.output,
            "gen_ai.usage.cache_read.input_tokens" to r.usage?.cachedInput,
            "gen_ai.usage.cache_creation.input_tokens" to r.usage?.cacheWrite,
            "codetwill.cache_write.30m" to r.usage?.cacheWrite30m,
            "codetwill.cache_write.12h" to r.usage?.cacheWrite12h
        ))
        for (tool in r.tools) {
            span("tool." + tool.name, group, tool.offsetMs, tool.durationMs, tool.succeeded)
        }
    }
    val resource = mapOf("attributes" to listOf(attribute("service.name", "CodeTwill")))
    val scope = mapOf("scope" to mapOf("name" to "dev.luke.assistant"), "spans" to spans)
    return Gson().toJson(mapOf("resourceSpans" to listOf(mapOf("resource" to resource, "scopeSpans" to listOf(scope)))))
}
