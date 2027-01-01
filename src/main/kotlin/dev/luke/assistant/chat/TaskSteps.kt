package dev.luke.assistant

import com.intellij.icons.AllIcons
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

// Restored steps only use existing, structured measurements. Live search terms stay in the running UI.
internal fun TaskMetrics.stepLines(): List<String> = buildList {
    for ((index, round) in traces.withIndex()) {
        val label = listOfNotNull("第 ${index + 1} 轮", round.kind?.label, round.issue?.label,
            round.repairs?.values?.sum()?.let { "本地修正 $it 处" })
        add(round.offsetMs to label.joinToString(" · "))
        for (tool in round.tools) {
            val action = when (tool.name) {
                "list_files" -> "浏览目录"
                "search_files" -> "查找文件"
                "search_code" -> "搜索代码"
                "find_symbol" -> "定位声明"
                "find_references" -> "追踪引用"
                "read_file" -> "读取片段"
                else -> "工程检索"
            }
            add(tool.offsetMs to if (tool.succeeded) action else "$action · 未完成")
        }
    }
    for (check in checks.orEmpty()) {
        val count = check.tests?.let { " · $it 项测试" }.orEmpty()
        add(check.offsetMs to "${check.site.label} · ${check.state.label}$count")
    }
}.sortedBy { it.first }.map { it.second }

internal class TaskSteps(initial: String) : JPanel(BorderLayout()) {
    private val steps = mutableListOf<String>()
    private val disclosure = iconButton("任务步骤", AllIcons.General.ChevronRight, ::toggle)
    private val status = JLabel().apply {
        font = JBFont.small()
        foreground = UIUtil.getContextHelpForeground()
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (disclosure.isVisible && e.button == MouseEvent.BUTTON1 && e.clickCount == 1) toggle()
            }
        })
    }
    private var details: JBScrollPane? = null
    private val body get() = details?.viewport?.view as? JBTextArea

    init {
        isOpaque = false
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(disclosure, BorderLayout.WEST)
            add(status)
        }, BorderLayout.NORTH)
        status.icon = com.intellij.ui.AnimatedIcon.Default.INSTANCE
        update(initial)
    }

    private fun toggle() {
        val old = details
        if (old != null) {
            remove(old)
            details = null
            disclosure.icon = AllIcons.General.ChevronRight
        } else {
            val area = JBTextArea(6, 1).apply {
                accessibleContext.accessibleName = "任务步骤明细"
                font = status.font
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                margin = JBUI.insets(4, 8)
            }
            details = JBScrollPane(area).apply {
                border = JBUI.Borders.empty()
                horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            }.also { add(it, BorderLayout.CENTER) }
            disclosure.icon = AllIcons.General.ChevronDown
            display()
        }
        revalidate()
        repaint()
    }

    private fun display() {
        body?.let {
            it.text = steps.joinToString("\n")
            it.caretPosition = 0
        }
    }

    fun update(message: String) {
        if (steps.lastOrNull() == message) return
        status.text = message
        status.toolTipText = message
        steps += message
        body?.append("\n$message")
    }

    fun complete(summary: String, metrics: TaskMetrics?) {
        status.icon = null
        status.text = summary
        status.toolTipText = summary
        steps.clear()
        steps.addAll(metrics?.stepLines().orEmpty())
        disclosure.isVisible = steps.isNotEmpty()
        disclosure.toolTipText = "查看生成时的步骤，最新验证状态见文件审阅区"
        if (steps.isEmpty()) {
            if (body != null) toggle()
            status.cursor = Cursor.getDefaultCursor()
        }
        display()
    }
}
