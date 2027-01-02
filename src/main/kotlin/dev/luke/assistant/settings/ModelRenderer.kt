package dev.luke.assistant

import com.intellij.ui.JBColor
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import java.awt.*
import javax.swing.*

private enum class Capability(val label: String) {
    IMAGE("图片"), AUDIO("音频"), VIDEO("视频"), FILE("文件"), REASON("推理"), TOOLS("工具调用")
}

private fun ModelInfo.badges() = buildList {
    if (acceptsImages == true) add(Capability.IMAGE)
    if (inputs?.contains("audio") == true) add(Capability.AUDIO)
    if (inputs?.contains("video") == true) add(Capability.VIDEO)
    if (inputs?.contains("file") == true) add(Capability.FILE)
    if (effortLevels.isNotEmpty() || parameters?.any { it == "reasoning" || it == "reasoning_effort" } == true)
        add(Capability.REASON)
    if (parameters?.contains("tools") == true) add(Capability.TOOLS)
}

private fun ModelInfo.subtitle(): String {
    if (id == AUTO_MODEL) return "按任务风险、模型能力与费用选择"
    val labels = badges().map { it.label }.toMutableList()
    if (inputs == null) labels.add(0, "输入能力未声明")
    else if (inputs == setOf("text")) labels.add(0, "文本")
    specialty?.let { labels.add(0, it) }
    if (publicCatalog) labels.add(0, "公共目录，权限未核实")
    return labels.joinToString(" · ")
}

internal fun ModelInfo.description(): String {
    if (id == AUTO_MODEL) return subtitle()
    val length = contextLength?.let { " · 上下文 $it" }.orEmpty()
    val hint = if (inputs?.any { it in setOf("audio", "video", "file") } == true)
        "。插件发送文本和图片，文件按文本摘录。" else ""
    return "$id · ${subtitle()}$length$hint"
}

private class CapabilityIcons(private val items: List<Capability>) : Icon {
    override fun getIconWidth() = JBUI.scale((items.size * 18 - 5).coerceAtLeast(0))
    override fun getIconHeight() = JBUI.scale(13)
    override fun paintIcon(c: Component, graphics: Graphics, x: Int, y: Int) {
        val g = graphics.create() as Graphics2D
        try {
            g.translate(x, y)
            val scale = iconHeight / 16.0
            g.scale(scale, scale)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.stroke = BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.color = c.foreground
            for (item in items) {
                when (item) {
                    Capability.IMAGE -> {
                        g.drawRoundRect(1, 2, 14, 12, 4, 4)
                        g.fillOval(4, 4, 3, 3)
                        g.drawPolyline(intArrayOf(2, 6, 8, 11, 14), intArrayOf(12, 9, 11, 7, 10), 5)
                    }
                    Capability.AUDIO -> for ((i, height) in listOf(2, 5, 7, 4, 2).withIndex())
                        g.drawLine(2 + 3 * i, 8 - height, 2 + 3 * i, 8 + height)
                    Capability.VIDEO -> {
                        g.drawRoundRect(1, 3, 10, 10, 3, 3)
                        g.drawPolyline(intArrayOf(11, 15, 15, 11), intArrayOf(7, 4, 12, 9), 4)
                    }
                    Capability.FILE -> {
                        g.drawPolygon(intArrayOf(3, 10, 13, 13, 3), intArrayOf(1, 1, 4, 15, 15), 5)
                        g.drawLine(6, 7, 10, 7)
                        g.drawLine(6, 10, 10, 10)
                    }
                    Capability.REASON -> {
                        g.drawArc(3, 1, 10, 10, -45, 270)
                        g.drawLine(5, 10, 6, 12)
                        g.drawLine(11, 10, 10, 12)
                        g.drawLine(6, 12, 10, 12)
                        g.drawLine(7, 15, 9, 15)
                    }
                    Capability.TOOLS -> {
                        g.drawArc(7, 1, 8, 8, 100, 256)
                        g.drawPolyline(intArrayOf(7, 1, 4, 10), intArrayOf(6, 12, 15, 9), 4)
                        g.drawPolyline(intArrayOf(11, 10, 12, 15), intArrayOf(1, 4, 6, 5), 4)
                    }
                }
                g.translate(18.0 * 16 / 13, 0.0)
            }
        } finally { g.dispose() }
    }
}

internal class ModelRenderer(private val fill: Boolean) : ListCellRenderer<ModelInfo> {
    private val compact = DefaultListCellRenderer()
    private val name = JLabel()
    private val detail = JLabel().apply { font = JBFont.small() }
    private val icons = JLabel()
    private val row = JPanel(BorderLayout(0, JBUI.scale(2))).apply {
        border = JBUI.Borders.empty(6, 10)
        add(this@ModelRenderer.name)
        add(JPanel(BorderLayout(JBUI.scale(6), 0)).also {
            it.isOpaque = false
            it.add(detail)
            it.add(icons, BorderLayout.EAST)
        }, BorderLayout.SOUTH)
    }

    override fun getListCellRendererComponent(list: JList<out ModelInfo>, item: ModelInfo?, index: Int,
                                              selected: Boolean, focus: Boolean): Component {
        if (index < 0 || item == null) {
            compact.getListCellRendererComponent(list, item, index, selected, focus)
            compact.text = item?.name ?: "选择模型"
            compact.border = JBUI.Borders.empty(2, 5)
            return compact
        }
        row.background = if (selected) list.selectionBackground else list.background
        name.foreground = if (selected) list.selectionForeground else list.foreground
        detail.foreground = if (selected) list.selectionForeground else JBColor(0x586373, 0xB2BAC5)
        icons.foreground = if (selected) list.selectionForeground else JBColor(0x3866A0, 0x90B8F5)
        name.text = item.name
        detail.text = if (fill) when {
            item.fim == true -> "前后缀补全"
            item.chatFill -> (if (item.publicCatalog) "公共目录，权限未核实 · " else "对话式补全 · ") + item.id
            else -> "补全能力未验证"
        } else item.subtitle()
        icons.icon = if (fill) null else CapabilityIcons(item.badges())
        row.toolTipText = item.description()
        row.accessibleContext.accessibleName = item.name + "，" + detail.text
        row.preferredSize = JBUI.size(380, 48)
        return row
    }
}
