package dev.luke.assistant

import java.math.BigDecimal

data class ToolTrace(val name: String, val offsetMs: Long, val durationMs: Long, val succeeded: Boolean)
enum class LocalRepair { PATH, DIRECTORY, IDENTIFIER, NUMBER, TITLE, DECLARATION }
enum class RequestKind(val label: String) {
    INITIAL("首次"), CONTEXT("补充上下文"), CORRECTION("纠错"), EXPAND("扩容"), UPGRADE("升级"), SUMMARY("压缩")
}
enum class RoundIssue(val label: String) {
    TEST_FAILURE("项目验证失败"), PLAN_CHANGED("用户调整了计划"), AMENDED("补充要求，旧回复已作废"), MISSING_LINKS("关联引用遗漏"),
    TOOL_BATCH("检索列表格式或数量错误"), TOOL_ARGUMENTS("检索参数错误"), UNKNOWN_TOOL("未授权的工具"),
    EDIT_FORMAT("提案格式异常"), PROPOSAL_REJECTED("提案未通过校验"), CITATION("引用行未核实"),
    QUESTION_FORMAT("确认问题格式不符"), EDIT_ANCHOR("修改原文不匹配"), UNREAD_SOURCE("缺少已读取的文件标识"),
    JAVA_DIAGNOSTIC("Java 静态检查发现新错误"), PYTHON_IMPORT("Python 缺少示例中的导入"), OUTPUT_LIMIT("输出达到上限"),
    EMPTY_RESPONSE("回复正文为空"), STREAM_ERROR("服务在响应流中报错"), STREAM_INCOMPLETE("缺少响应结束标记")
}
data class RoundTrace(val offsetMs: Long, val durationMs: Long, val firstTokenMs: Long?, val usage: Usage?,
                      val finished: Boolean, val tools: MutableList<ToolTrace> = mutableListOf(),
                      val charge: Charge? = null, val issue: RoundIssue? = null, val cacheSavings: BigDecimal? = null,
                      val outputLimit: Int? = null, val model: String? = null, val effort: Effort? = null,
                      val upgrade: RoundIssue? = null, val kind: RequestKind? = null,
                      val repairs: Map<LocalRepair, Int>? = null, val upgradeEligible: Boolean? = null)

data class TaskMetrics(
    val outcome: String, val effort: Effort, val startedAtMs: Long, val durationMs: Long, val firstTokenMs: Long?,
    val rounds: Int, val toolCalls: Int, val duplicates: Int, val inputTokens: Long?, val outputTokens: Long?,
    val cost: BigDecimal?, val traces: List<RoundTrace>, val currency: String? = null, val costSource: String? = null,
    val routed: Boolean = false, val routeReason: String? = null, val kind: String? = null,
    val risk: Risk? = null, val firstVisibleMs: Long? = null, val excluded: Map<String, Int>? = null,
    val checks: List<CheckTrace>? = null, val planWaitMs: Long? = null,
    val prepareMs: Long? = null, val parseMs: Long? = null, val renderMs: Long? = null
) {
    val localRepairCount get() = traces.sumOf { it.repairs?.values?.sum() ?: 0 }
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

// The isolated evaluator can reuse a verified request prefix. The IDE supplies no replay.
internal interface RequestReplay {
    fun lookup(model: String, effort: Effort, turns: List<Turn>, outputLimit: Int): Reply?
    fun record(reply: Reply)
    fun opportunity(round: Int)
}

// Only keep numeric measurements and known operation names. Never retain request or response bodies.
internal class TaskTrace(private var effort: Effort, private val budget: RequestBudget?,
                         private val route: RouteDecision? = null, private var model: String? = null,
                         private val replay: RequestReplay? = null) {
    var initialPlanWaitMs = 0L
    private var upgrade: RoundIssue? = null
    private var dispatched = false
    private var firstVisible: Long? = null
    val visible get() = firstVisible != null

    fun showAnswer() {
        if (!visible) firstVisible = elapsed()
    }

    fun switchTo(endpoint: Endpoint, issue: RoundIssue) {
        model = endpoint.model
        effort = endpoint.effort
        upgrade = issue
    }

    fun dispatched() { dispatched = true }

    var tariff: Tariff? = null
    private val startedAt = System.currentTimeMillis()
    private val start = System.nanoTime()
    private fun elapsed() = (System.nanoTime() - start) / 1_000_000L
    private val requests = mutableListOf<RoundTrace>()
    private val initialTools = mutableListOf<ToolTrace>()
    val rounds get() = requests.size
    val lastIssue get() = requests.lastOrNull()?.issue
    var duplicates = 0
    var outcome = "error"

    fun reject(issue: RoundIssue, eligible: Boolean? = null) {
        requests[requests.lastIndex] = requests.last().copy(issue = issue, upgradeEligible = eligible)
    }

    fun repaired(changes: List<LocalRepair>) {
        if (changes.isEmpty()) return
        val last = requests.last()
        val counts = last.repairs.orEmpty().toMutableMap()
        for (repair in changes) counts[repair] = (counts[repair] ?: 0) + 1
        requests[requests.lastIndex] = last.copy(repairs = counts)
    }

    suspend fun request(turns: List<Turn>, outputLimit: Int, kind: RequestKind = RequestKind.INITIAL,
                        send: suspend (firstToken: () -> Unit) -> Reply): Reply {
        val shared = replay?.lookup(checkNotNull(model), effort, turns, outputLimit)
        val billing = budget.takeIf { shared == null }
        val quote = billing?.reserve(turns, outputLimit, tariff)
        if (billing != null && quote == null) {
            outcome = billing.stopped!!
            throw ServiceProblem("评测预算不足或无法计价，已停止后续请求。")
        }
        val offset = elapsed()
        var first: Long? = null
        var reply: Reply? = null
        var failure: ServiceProblem? = null
        dispatched = false
        try {
            reply = shared ?: send { if (first == null) first = elapsed() - offset }.also { replay?.record(it) }
            return reply
        } catch (ex: ServiceProblem) {
            outcome = "request_error"
            failure = ex
            throw ex
        } finally {
            val instant = if (tariff?.currency == "CNY") startedAt + elapsed() else startedAt + offset
            val usage = reply?.usage ?: failure?.usage
            val charge = reply?.reported ?: failure?.reported ?: usage?.let { tariff?.estimate(it, instant) }
            val savings = usage?.let {
                tariff?.takeIf { t -> t.currency == charge?.currency }?.rates(it.input, instant)?.cacheSavings(it)
            }
            // A local rejection (revoked access, cooldown) never reached the provider.
            if (dispatched || reply != null || usage != null || charge != null) {
                if (quote != null) billing.record(quote, charge)
                requests += RoundTrace(offset, elapsed() - offset, first, usage, reply?.finished == true,
                    tools = if (requests.isEmpty()) initialTools else mutableListOf(),
                    charge = charge, issue = failure?.issue, cacheSavings = savings, outputLimit = outputLimit,
                    model = model, effort = effort, upgrade = upgrade, kind = kind)
            } else if (quote != null) billing.release(quote)
            upgrade = null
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
        return TaskMetrics(outcome, requests.lastOrNull()?.effort ?: effort, startedAt, elapsed(), first, rounds, requests.sumOf { it.tools.size },
            duplicates, usage?.sumOf { it.input.toLong() }, usage?.sumOf { it.output.toLong() },
            charges?.sumOf { it.amount }, requests, charges?.first()?.currency,
            charges?.let { all -> all.map { it.source }.distinct().singleOrNull() ?: "mixed" },
            route?.reason != null, route?.reason, route?.kind, route?.risk, firstVisible, route?.excluded?.takeIf { it.isNotEmpty() },
            prepareMs = requests.firstOrNull()?.let { (it.offsetMs - initialPlanWaitMs).coerceAtLeast(0) })
    }
}
