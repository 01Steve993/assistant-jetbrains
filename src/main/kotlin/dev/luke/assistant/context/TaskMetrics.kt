package dev.luke.assistant

import java.math.BigDecimal

data class ToolTrace(val name: String, val offsetMs: Long, val durationMs: Long, val succeeded: Boolean)
enum class RoundIssue(val label: String) {
    TOOL_BATCH("检索列表格式或数量错误"), TOOL_ARGUMENTS("检索参数错误"), UNKNOWN_TOOL("未授权的工具"),
    EDIT_FORMAT("提案格式异常"), PROPOSAL_REJECTED("提案未通过校验"), CITATION("引用行未核实"),
    EDIT_ANCHOR("修改原文不匹配"), UNREAD_SOURCE("缺少已读取的文件标识"),
    JAVA_DIAGNOSTIC("Java 静态检查发现新错误"), PYTHON_IMPORT("Python 缺少示例中的导入"), OUTPUT_LIMIT("输出达到上限"),
    EMPTY_RESPONSE("回复正文为空"), STREAM_ERROR("服务在响应流中报错"), STREAM_INCOMPLETE("缺少响应结束标记")
}
data class RoundTrace(val offsetMs: Long, val durationMs: Long, val firstTokenMs: Long?, val usage: Usage?,
                      val finished: Boolean, val tools: MutableList<ToolTrace> = mutableListOf(),
                      val charge: Charge? = null, val issue: RoundIssue? = null, val cacheSavings: BigDecimal? = null,
                      val outputLimit: Int? = null)

data class TaskMetrics(
    val outcome: String, val effort: Effort, val startedAtMs: Long, val durationMs: Long, val firstTokenMs: Long?,
    val rounds: Int, val toolCalls: Int, val duplicates: Int, val inputTokens: Long?, val outputTokens: Long?,
    val cost: BigDecimal?, val traces: List<RoundTrace>, val currency: String? = null, val costSource: String? = null,
    val routed: Boolean = false
) {
    val cachedInput: Long? get() {
        if (rounds == 0 || traces.size != rounds || inputTokens == null) return null
        return traces.sumOf { it.usage?.cachedInput?.toLong() ?: return null }
    }
    val cacheFraction: Double? get() = inputTokens?.takeIf { it > 0 }?.let { cachedInput?.toDouble()?.div(it) }
    val cacheSavings: BigDecimal? get() {
        if (cost == null || cachedInput == null) return null
        return traces.sumOf { it.cacheSavings ?: return null }
    }
}

// Only keep numeric measurements and known operation names. Never retain request or response bodies.
internal class TaskTrace(private val effort: Effort, private val budget: RequestBudget?) {
    var tariff: Tariff? = null
    private val startedAt = System.currentTimeMillis()
    private val start = System.nanoTime()
    private fun elapsed() = (System.nanoTime() - start) / 1_000_000L
    private val requests = mutableListOf<RoundTrace>()
    private val initialTools = mutableListOf<ToolTrace>()
    val rounds get() = requests.size
    var duplicates = 0
    var outcome = "error"

    fun reject(issue: RoundIssue) {
        requests[requests.lastIndex] = requests.last().copy(issue = issue)
    }

    suspend fun request(turns: List<Turn>, outputLimit: Int, send: suspend (firstToken: () -> Unit) -> Reply): Reply {
        if (budget != null && !budget.admit(turns, outputLimit, tariff)) {
            outcome = budget.stopped!!
            throw ServiceProblem("评测预算不足或无法计价，已停止后续请求。")
        }
        val offset = elapsed()
        var first: Long? = null
        var reply: Reply? = null
        var failure: ServiceProblem? = null
        try {
            reply = send { if (first == null) first = elapsed() - offset }
            return reply
        } catch (ex: ServiceProblem) {
            outcome = "request_error"
            failure = ex
            throw ex
        } finally {
            val instant = if (tariff?.currency == "CNY") startedAt + elapsed() else startedAt + offset
            val usage = reply?.usage ?: failure?.usage
            val charge = reply?.reported ?: failure?.reported ?: usage?.let { tariff?.estimate(it, instant) }
            val savings = usage?.cachedInput?.let { hits ->
                val rates = tariff?.takeIf { it.currency == charge?.currency }?.rates(usage.input, instant)
                rates?.cachedInput?.let { discount ->
                    (rates.input - discount).takeIf { it.signum() >= 0 }?.multiply(hits.toBigDecimal())?.movePointLeft(6)
                }
            }
            budget?.record(charge)
            requests += RoundTrace(offset, elapsed() - offset, first, usage, reply?.finished == true,
                tools = if (requests.isEmpty()) initialTools else mutableListOf(),
                charge = charge, issue = failure?.issue, cacheSavings = savings, outputLimit = outputLimit)
        }
    }

    suspend fun <T> tool(name: String, execute: suspend () -> T): T {
        val offset = elapsed()
        var ok = false
        try {
            return execute().also { ok = true }
        } finally {
            val tools = requests.lastOrNull()?.tools ?: initialTools
            tools += ToolTrace(name, offset, elapsed() - offset, ok)
        }
    }

    fun finish(): TaskMetrics {
        val usage = requests.mapNotNull { it.usage }.takeIf { rounds > 0 && it.size == rounds }
        val charges = requests.mapNotNull { it.charge }.takeIf { all ->
            all.size == rounds && all.isNotEmpty() && all.all { it.currency == all.first().currency }
        }
        val first = requests.firstNotNullOfOrNull { r -> r.firstTokenMs?.plus(r.offsetMs) }
        return TaskMetrics(outcome, effort, startedAt, elapsed(), first, rounds, requests.sumOf { it.tools.size },
            duplicates, usage?.sumOf { it.input.toLong() }, usage?.sumOf { it.output.toLong() },
            charges?.sumOf { it.amount }, requests, charges?.first()?.currency,
            charges?.let { all -> all.map { it.source }.distinct().singleOrNull() ?: "mixed" })
    }
}
