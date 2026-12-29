package dev.luke.assistant

import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import javax.swing.JButton
import javax.swing.JOptionPane

private fun BigDecimal.money(currency: String?): String {
    val unit = if (currency == "CNY") "¥" else "$"
    return if (signum() > 0 && this < BigDecimal("0.000001")) "< " + unit + "0.000001"
        else unit + setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
}

private fun costLabel(source: String?) = when (source) {
    "reported" -> "服务商报告费用"
    "catalog" -> "目录价估算"
    "reference" -> "参考价估算"
    "manual" -> "自定义估算"
    "mixed" -> "合计（含估算）"
    else -> "预估费用"
}

private fun TaskMetrics.details() = buildString {
    val state = when (outcome) {
        "completed" -> "已回答"
        "proposed" -> "已生成提案，未自动采纳"
        "no_edits" -> "没有修改"
        "round_limit" -> "轮次上限"
        "context_limit" -> "上下文上限"
        "no_progress" -> "检索重复"
        "missing_references" -> "关联引用未处理"
        "incomplete" -> "响应未完成"
        "invalid_response" -> "提案格式异常"
        "invalid_proposal" -> "提案未通过校验"
        "invalid_citation" -> "文件引用未核实"
        "invalid_tool" -> "检索请求无效"
        "request_error" -> "模型请求失败"
        "cancelled" -> "已停止"
        else -> "任务失败"
    }
    appendLine("$state   ·   思考深度 ${effort.label}")
    appendLine("总耗时 $durationMs ms   ·   首段 ${firstTokenMs?.let { "$it ms" } ?: "未收到"}")
    appendLine("$rounds 轮请求   ·   $toolCalls 次工具调用   ·   跳过重复 $duplicates 次")
    if (inputTokens != null) appendLine("输入 $inputTokens   ·   输出 $outputTokens tokens")
    else appendLine("用量未完整上报，无法合计。")
    appendLine(costLabel(costSource) + "   " + (cost?.money(currency) ?: "未知（需完整用量和模型单价）"))
    for ((i, round) in traces.withIndex()) {
        appendLine()
        append("第 ${i+1} 轮   ·   模型 ${round.durationMs} ms")
        if (!round.finished) append("   ·   未完成")
        round.issue?.let { append("   ·   " + it.label) }
        appendLine()
        round.charge?.let { appendLine(costLabel(it.source) + "   " + it.amount.money(it.currency)) }
        val u = round.usage
        if (u != null) {
            append("输入 ${u.input}   ·   输出 ${u.output}")
            u.cachedInput?.let { append("   ·   输入中缓存命中 $it") }
            appendLine()
        } else appendLine("用量未上报")
        for (tool in round.tools) {
            appendLine("  ${tool.name}   ${tool.durationMs} ms" + if (!tool.succeeded) "   未完成" else "")
        }
    }
    appendLine()
    appendLine("首段从发送计时，包含模型返回的工具请求。")
    append("自动计价，实际扣费以账单为准。可在更多菜单自定义单价。")
}

internal fun metricsButton(metrics: TaskMetrics, editing: Boolean) = JButton().apply {
    val duration = String.format(Locale.ROOT, "%.1f s", metrics.durationMs / 1000.0)
    text = "用量 · $duration" + (metrics.cost?.let { " · " + it.money(metrics.currency) } ?: "")
    accessibleContext.accessibleName = "任务用量与耗时"
    toolTipText = "查看每轮请求、工具调用与费用，复制脱敏的 OpenTelemetry 记录"
    font = JBFont.small()
    foreground = UIUtil.getContextHelpForeground()
    isContentAreaFilled = false
    border = JBUI.Borders.empty(4, 6)
    addActionListener {
        val textArea = JBTextArea(metrics.details()).apply {
            isEditable = false
            border = JBUI.Borders.empty(10)
            caretPosition = 0
        }
        val panel = JBScrollPane(textArea).apply { preferredSize = JBUI.size(435, 330) }
        val option = JOptionPane.showOptionDialog(this, panel, "任务用量与耗时", JOptionPane.DEFAULT_OPTION,
            JOptionPane.PLAIN_MESSAGE, null, arrayOf("关闭", "复制 OTLP JSON"), "关闭")
        if (option == 1) copyText(metrics.otlpJson(editing))
    }
}
