package dev.luke.assistant

import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.JBColor
import com.intellij.icons.AllIcons
import com.intellij.util.ui.ColorIcon
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import javax.swing.*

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
    else -> "未提供计费依据"
}

private fun TaskMetrics.state() = when (outcome) {
    "completed" -> "已回答"
    "proposed" -> "已生成提案，未自动采纳"
    "no_edits" -> "没有修改"
    "round_limit" -> "轮次上限"
    "context_limit" -> "上下文上限"
    "no_progress" -> "检索重复"
    "missing_references" -> "关联引用未处理"
    "incomplete" -> "响应未完成"
    "output_limit" -> "输出达到上限"
    "invalid_response" -> "提案格式异常"
    "invalid_proposal" -> "提案未通过校验"
    "invalid_citation" -> "文件引用未核实"
    "invalid_tool" -> "检索请求无效"
    "request_error" -> "模型请求失败"
    "cancelled" -> "已停止"
    else -> "任务失败"
}

private fun Long.countLabel() = String.format(Locale.US, "%,d", this)
private fun Long.elapsedLabel() = if (this < 1000) "$this ms" else String.format(Locale.ROOT, "%.2f s", this / 1000.0)

private val incoming = JBColor(0x356DD1, 0x669CF8)
private val outgoing = JBColor(0x8653C5, 0xBC96F3)
private val cached = JBColor(0x147864, 0x55C7AB)
private val track = JBColor(0xDFE4EC, 0x454B54)
private val secondary = JBColor(0x586373, 0xB2BAC5)

private fun label(value: String, bold: Boolean = false, small: Boolean = false) = JLabel().apply {
    putClientProperty("html.disable", true)
    text = value
    if (small) { font = JBFont.small(); foreground = secondary }
    if (bold) font = font.deriveFont(Font.BOLD)
}

private fun modelLabel(id: String, small: Boolean = false) = label(id, bold = !small, small = small).apply {
    toolTipText = id
    val size = preferredSize
    if (size.width > JBUI.scale(326)) preferredSize = Dimension(JBUI.scale(326), size.height)
}

private fun pair(left: JComponent, right: JComponent) = JPanel(BorderLayout(JBUI.scale(12), 0)).apply {
    isOpaque = false
    add(left)
    add(right, BorderLayout.EAST)
}

private fun Stack.distribution(title: String, detail: String, fraction: Double?, first: Color, last: Color,
                               left: String, right: String) {
    row(pair(label(title, bold = true), label(detail, small = true)), 18)
    if (fraction != null) {
        val bar = object : JPanel() {
            override fun paintComponent(graphics: Graphics) {
                val g = graphics.create() as Graphics2D
                try {
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    val split = (width * fraction).toInt().coerceIn(0, width)
                    val gap = if (split in 1 until width) JBUI.scale(3) else 0
                    g.color = first
                    if (split > 0) g.fillRoundRect(0, 0, split, height, height, height)
                    g.color = last
                    if (width - split > gap) g.fillRoundRect(split + gap, 0, width - split - gap, height, height, height)
                } finally { g.dispose() }
            }
        }
        bar.isOpaque = false
        bar.preferredSize = JBUI.size(1, 8)
        bar.accessibleContext.accessibleName = "$title，$left，$right"
        row(bar, 8)
    }
    fun key(text: String, color: Color) = label(text, small = true).apply {
        if (fraction != null) icon = ColorIcon(JBUI.scale(8), color)
        iconTextGap = JBUI.scale(6)
    }
    row(pair(key(left, first), key(right, last)), 6)
}

internal fun subtotal(rounds: List<RoundTrace>): String {
    val known = rounds.mapNotNull { it.charge }
    if (known.isEmpty()) return "费用未知"
    val sum = known.groupBy { it.currency }.map { (currency, charges) ->
        charges.sumOf { it.amount }.money(currency)
    }.joinToString(" + ")
    return if (known.size == rounds.size) sum else "已知 $sum · ${rounds.size - known.size} 轮未知"
}

internal fun TaskMetrics.routingLines(): List<String> = buildList {
    val switch = traces.indexOfFirst { it.upgrade != null }
    val original = if (switch < 0) traces else traces.take(switch)
    val corrections = original.filter { it.kind == RequestKind.CORRECTION }
    if (corrections.isNotEmpty()) add("原模型纠错 ${corrections.size} 轮 · ${subtotal(corrections)}")
    if (switch >= 0) {
        val suffix = traces.drop(switch)
        add("${suffix.first().upgrade?.label} · 换模后 ${suffix.size} 轮 · ${subtotal(suffix)}")
    } else if (routed) {
        val first = original.firstOrNull { it.upgradeEligible == true }?.issue
        add(if (first == null) "未换模" else "${first.label} · 已满足初次纠错条件，未换模")
    }
}

private fun routeLine(value: String) = JBTextArea(value).apply {
    font = JBFont.small()
    foreground = secondary
    isEditable = false
    isOpaque = false
    lineWrap = true
    wrapStyleWord = true
    border = JBUI.Borders.empty()
    setSize(JBUI.scale(464), Short.MAX_VALUE.toInt())
}

internal fun TaskMetrics.panel(model: String, editing: Boolean): JPanel {
    val summary = Stack()
    val cost = label(this.cost?.money(currency) ?: subtotal(traces), bold = true).apply {
        font = font.deriveFont(font.size2D + JBUI.scale(9))
    }
    val source = label(if (this.cost == null) "见各轮计费明细" else costLabel(costSource), small = true)
    val mode = if (editing) "编辑" else "问答"
    val route = if (routed) "自动路由" else "手动选择"
    summary.row(pair(modelLabel(model), label("$mode  ·  $route", small = true)))
    routeReason?.let { summary.row(routeLine(it), 4) }
    for (line in routingLines()) summary.row(routeLine(line), 3)
    excluded?.let {
        val reasons = mapOf("endpoint" to "接口不匹配", "image" to "图片能力未确认", "context" to "窗口不足", "access" to "权限未确认")
        val counts = it.map { (k, n) -> "${reasons[k] ?: k} $n" }.joinToString("  ·  ")
        summary.row(routeLine("已排除  $counts"), 3)
    }
    summary.row(pair(cost, label(state(), bold = true)), 12)
    summary.row(pair(source, label("总耗时 ${durationMs.elapsedLabel()}   ·   首个 Token ${firstTokenMs?.elapsedLabel() ?: "未收到"}", small = true)), 2)
    firstVisibleMs?.let { summary.row(label("首段正文 ${it.elapsedLabel()}", small = true), 3) }
    val byModel = traces.groupBy { it.model ?: model }
    if (byModel.size > 1) for ((id, rounds) in byModel)
        summary.row(pair(modelLabel(id, small = true), label(subtotal(rounds), small = true)), 6)
    val total = if (inputTokens != null && outputTokens != null) inputTokens + outputTokens else null
    summary.distribution("Token 用量", total?.let { "合计 ${it.countLabel()}" } ?: "未完整上报",
        if (inputTokens != null && total != null && total > 0) inputTokens.toDouble() / total else null, incoming, outgoing,
        "输入 ${inputTokens?.countLabel() ?: "未知"}", "输出 ${outputTokens?.countLabel() ?: "未知"}")
    val hits = cachedInput
    val rate = cacheFraction?.let { String.format(Locale.ROOT, "%.1f%%", it * 100) } ?: "未知"
    val net = cacheSavings?.let {
        if (it.signum() < 0) "缓存净支出 ${it.abs().money(currency)}" else "预计节省 ${it.money(currency)}"
    } ?: "节省金额未知"
    summary.distribution("输入缓存命中率  $rate", net,
        cacheFraction, cached, track, "命中 ${hits?.countLabel() ?: "未知"}",
        "未命中 ${if (hits != null && inputTokens != null) (inputTokens - hits).countLabel() else "未知"}")
    val duplicatesLabel = if (duplicates == 0) "" else "  ·  跳过重复 $duplicates 次"
    summary.row(JSeparator(), 18)
    summary.row(pair(label("请求明细", bold = true), label("$rounds 轮  ·  $toolCalls 次工具调用$duplicatesLabel", small = true)), 14)
    val list = Stack()
    val timings = listOfNotNull(prepareMs?.let { "准备 ${it.elapsedLabel()}" },
        parseMs?.let { "解析 ${it.elapsedLabel()}" }, renderMs?.let { "排版 ${it.elapsedLabel()}" })
    if (timings.isNotEmpty()) list.row(label(timings.joinToString("   ·   "), small = true).apply {
        toolTipText = "首次请求前的准备（不含等待计划确认）、累计 Markdown 解析和界面内容更新。与网络请求可能重叠。"
    }, 6)
    planWaitMs?.takeIf { it > 0 }?.let { list.row(label("等待确认计划 ${it.elapsedLabel()}", small = true), 5) }
    if (localRepairCount > 0) list.row(label("本地修正 $localRepairCount 处格式问题，未额外请求模型", small = true), 5)
    checks.orEmpty().forEachIndexed { index, check ->
        val result = check.state.label + (check.tests?.let { " · $it 项测试" } ?: "")
        val wait = if (check.approvalMs > 0) " · 授权 ${check.approvalMs.elapsedLabel()}" else ""
        list.row(pair(label("验证 ${index + 1}  ·  ${check.site.label}  ·  $result"),
            label("${check.elapsedMs.elapsedLabel()}$wait", small = true)), 7)
    }
    if (list.componentCount > 0) list.row(JSeparator(), 10)
    for ((i, round) in traces.withIndex()) {
        val result = round.issue?.label ?: if (!round.finished) "未完成" else null
        val kind = round.kind?.let { " · ${it.label}" }.orEmpty()
        val line = label("第 ${i + 1} 轮$kind    ${round.durationMs.elapsedLabel()}" + (result?.let { "  ·  $it" } ?: ""))
        round.outputLimit?.let { line.toolTipText = "本轮输出上限 $it Token" }
        list.row(pair(line, label(round.charge?.amount?.money(round.charge.currency) ?: "未知", bold = true)), 10)
        round.upgrade?.let { list.row(label("自动切换 · ${it.label}", small = true), 3) }
        round.model?.let { id ->
            val config = "$id  ·  ${round.effort?.label ?: effort.label}"
            list.row(pair(modelLabel(config, small = true),
                label(if (round.charge == null) "费用未知" else costLabel(round.charge.source), small = true)), 3)
        }
        val amount = round.usage?.let { u ->
            "输入 ${u.input}   输出 ${u.output}" + (u.cachedInput?.let { "   命中 $it" } ?: "   命中未知") +
                (u.cacheWrite?.let { "   写入 $it" } ?: "")
        } ?: "用量未上报"
        list.row(pair(label(amount, small = true), label("首段 ${round.firstTokenMs?.elapsedLabel() ?: "未收到"}", small = true)), 3)
        for (tool in round.tools) {
            val operation = label(tool.name + if (tool.succeeded) "" else "  ·  未完成", small = true)
            operation.icon = AllIcons.Actions.ShowCode
            list.row(pair(operation, label(tool.durationMs.elapsedLabel(), small = true)), 4)
        }
        if (i < traces.lastIndex) list.row(JSeparator(), 10)
    }
    val view = JBScrollPane(list).apply {
        border = JBUI.Borders.empty()
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        viewport.isOpaque = false
        isOpaque = false
        preferredSize = Dimension(JBUI.scale(468), list.preferredSize.height.coerceAtMost(JBUI.scale(198)))
    }
    val note = label("档位 ${effort.label}  ·  缓存净额含已知写入费，实际费用以账单为准。", small = true)
    note.toolTipText = "命中仍占上下文。换模后费用只统计实际轮次。首段包含模型返回的工具请求。"
    return JPanel(BorderLayout(0, JBUI.scale(4))).apply {
        border = JBUI.Borders.empty(6, 6, 2, 6)
        add(summary, BorderLayout.NORTH)
        add(view)
        note.border = JBUI.Borders.emptyTop(10)
        add(note, BorderLayout.SOUTH)
    }
}

internal fun metricsButton(item: Exchange) = JButton().apply {
    val initial = checkNotNull(item.metrics)
    text = "用量 · " + initial.durationMs.elapsedLabel() + (initial.cost?.let { " · " + it.money(initial.currency) } ?: "")
    accessibleContext.accessibleName = "任务用量与耗时"
    toolTipText = "查看各轮请求、缓存、工具调用、验证与费用，复制脱敏的 OpenTelemetry 记录"
    font = JBFont.small()
    foreground = UIUtil.getContextHelpForeground()
    isContentAreaFilled = false
    border = JBUI.Borders.empty(4, 6)
    addActionListener {
        val metrics = checkNotNull(item.metrics)
        val option = JOptionPane.showOptionDialog(this, metrics.panel(item.model, item.edit), "任务用量与耗时", JOptionPane.DEFAULT_OPTION,
            JOptionPane.PLAIN_MESSAGE, null, arrayOf("关闭", "复制 OTLP JSON"), "关闭")
        if (option == 1) copyText(metrics.otlpJson(item.edit))
    }
}
