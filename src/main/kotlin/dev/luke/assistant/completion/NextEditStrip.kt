package dev.luke.assistant

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.*

internal class GoToNextEdit : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        e.presentation.isEnabledAndVisible = editor != null &&
            e.project?.getServiceIfCreated(NextEdits::class.java)?.available(editor) == true
    }
    override fun actionPerformed(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        e.project?.service<NextEdits>()?.let { if (it.available(editor)) it.jump() }
    }
}

internal class NextEditStrip(
    private val manager: FileEditorManager, private val fileEditor: FileEditor, next: NextEditPlan,
    jump: (Int) -> Unit, preview: () -> Unit, dismiss: () -> Unit
) {
    private val row = JPanel(BorderLayout(JBUI.scale(8), 0))

    init {
        val top = next.sites.first()
        val name = top.site.target.file.name
        val label = if (next.limited || !top.canPreview) "待核对" else "下一处"
        row.border = JBUI.Borders.empty(2, 8, 2, 4)
        row.add(ActionLink("$label · $name:${top.site.line}").apply {
            toolTipText = top.label
            addActionListener { jump(0) }
        }, BorderLayout.CENTER)
        row.add(JPanel(FlowLayout(FlowLayout.TRAILING, JBUI.scale(8), 0)).apply {
            if (next.sites.size > 1) add(ActionLink("共 ${next.sites.size} 处").apply {
                addActionListener {
                    val popup = JPopupMenu()
                    next.sites.forEachIndexed { index, item ->
                        popup.add(JMenuItem(item.label).apply {
                            putClientProperty("html.disable", true)
                            addActionListener { jump(index) }
                        })
                    }
                    popup.show(this, 0, height)
                }
            })
            if (top.canPreview) add(ActionLink("预览改动").apply { addActionListener { preview() } })
            add(iconButton("忽略这次建议", AllIcons.Actions.Close, dismiss))
        }, BorderLayout.EAST)
        manager.addBottomComponent(fileEditor, row)
    }

    fun remove() {
        if (fileEditor.isValid) manager.removeBottomComponent(fileEditor, row)
    }
}
