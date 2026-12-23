package dev.luke.assistant

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.diff.util.Side
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import java.beans.PropertyChangeListener
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.*

class ReviewPanel(private val project: Project, private val proposal: Proposal, owner: Disposable) :
    JPanel(BorderLayout(8, 8)) {
    private val diff = DiffManager.getInstance().createRequestPanel(project, owner, null)
    private val files = JBList<FileChange>(proposal.files)
    private val parts = JBList<String>()
    private val info = JLabel()
    private val acceptAll = action("全部采纳") { decide(true, 0) }
    private val rejectAll = action("全部拒绝") { decide(false, 0) }
    private val acceptFile = action("采纳文件") { decide(true, 1) }
    private val rejectFile = action("拒绝文件") { decide(false, 1) }
    private val acceptPart = action("采纳此段") { decide(true, 2) }
    private val rejectPart = action("拒绝此段") { decide(false, 2) }
    private var changing = false
    private var visibleParts = emptyList<Part>()
    private val current get() = files.selectedValue
    private val selected get() = visibleParts.getOrNull(parts.selectedIndex - 1)

    init {
        border = JBUI.Borders.empty(6)
        files.selectionMode = ListSelectionModel.SINGLE_SELECTION
        parts.selectionMode = ListSelectionModel.SINGLE_SELECTION
        files.accessibleContext.accessibleName = "修改文件"
        parts.accessibleContext.accessibleName = "代码段"
        val left = JPanel(java.awt.GridLayout(2, 1, 0, 10))
        left.preferredSize = JBUI.size(235, 380)
        left.minimumSize = JBUI.size(160,180)
        left.add(section("文件", files, acceptFile, rejectFile))
        left.add(section("代码段 · 原始行号", parts, acceptPart, rejectPart).apply {
            add(row(action("上一处") { navigate(-1) }, action("下一处") { navigate(1) }), BorderLayout.NORTH)
        })
        add(JPanel(BorderLayout()).apply {
            add(info, BorderLayout.CENTER)
            add(row(rejectAll, acceptAll), BorderLayout.EAST)
        }, BorderLayout.NORTH)
        add(JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, diff.component).apply {
            dividerLocation = JBUI.scale(235)
            resizeWeight = 0.18
        }, BorderLayout.CENTER)
        add(JLabel("采纳后立即写入，可使用 IDE 撤销。批量操作仅处理待审内容。关闭后可从侧栏继续审阅。"), BorderLayout.SOUTH)
        files.addListSelectionListener { if (!changing && !it.valueIsAdjusting) refresh(false) }
        parts.addListSelectionListener { if (!changing && !it.valueIsAdjusting) showDiff() }
        files.selectedIndex = 0
        summary()
        val unsubscribe = proposal.listen { summary(); refresh(true) }
        Disposer.register(owner, Disposable { unsubscribe() })
    }

    fun select(file: FileChange) { files.setSelectedValue(file, true) }
    private fun navigate(step: Int) {
        if (current?.op != Operation.MODIFY || visibleParts.isEmpty()) return
        parts.selectedIndex = if (parts.selectedIndex <= 0 && step > 0) 1
            else (parts.selectedIndex - 1 + step).mod(visibleParts.size) + 1
        parts.ensureIndexIsVisible(parts.selectedIndex)
    }
    private fun action(label: String, work: () -> Unit) = JButton(label).apply { addActionListener { work() } }
    private fun row(vararg items: JComponent) = JPanel(FlowLayout(FlowLayout.LEADING, 4, 2)).apply {
        items.forEach { add(it) }
    }
    private fun section(title: String, list: JList<*>, accept: JButton, reject: JButton) =
        JPanel(BorderLayout(0, 6)).apply {
            border = JBUI.Borders.empty(3)
            add(JLabel(title), BorderLayout.NORTH)
            add(JBScrollPane(list), BorderLayout.CENTER)
            add(row(reject, accept), BorderLayout.SOUTH)
        }
    private fun summary() {
        info.text = "  ${proposal.files.size} 个文件    待审 ${proposal.count}    已采纳 ${proposal.accepted}    已拒绝 ${proposal.rejected}"
    }
    private fun decide(accept: Boolean, level: Int) {
        val file = if (level > 0) current ?: return else null
        val part = if (level > 1) selected ?: return else null
        try {
            if (!proposal.decide(project, accept, file, part))
                info.text = proposal.error.ifEmpty { "目标已变化或不可写，请重新生成。" }
        } catch (ex: Exception) { info.text = problem(ex) }
    }
    private fun refresh(after: Boolean) {
        changing = true
        val was = if (after) parts.selectedIndex else 0
        if (after && current?.pending?.isEmpty() == true && proposal.count > 0) {
            files.selectedIndex = proposal.files.indexOfFirst { it.pending.isNotEmpty() }
        }
        val f = current
        visibleParts = f?.takeIf { it.op == Operation.MODIFY }?.pending.orEmpty()
        val labels = visibleParts.mapIndexed { i, p ->
            val code = p.replacement.ifEmpty { f!!.original.substring(p.start, p.end) }
            val sign = when { p.replacement.isEmpty() -> "−"; p.end == p.start -> "+"; else -> "±" }
            "${i + 1}   $sign  L${f!!.line(p)}   " + code.trim().lineSequence().firstOrNull().orEmpty().take(42)
        }
        parts.setListData((listOf("全部待审代码段") + labels).toTypedArray())
        parts.selectedIndex = was.coerceIn(0, visibleParts.size)
        files.repaint()
        changing = false
        showDiff()
    }
    private fun showDiff() {
        val f = current ?: return
        val selectedPart = selected
        val pending = f.pending
        acceptAll.isEnabled = proposal.active && proposal.count > 0
        rejectAll.isEnabled = acceptAll.isEnabled
        acceptFile.isEnabled = proposal.active && pending.isNotEmpty()
        rejectFile.isEnabled = acceptFile.isEnabled
        acceptPart.isEnabled = proposal.active && selectedPart != null
        rejectPart.isEnabled = acceptPart.isEnabled
        val factory = DiffContentFactory.getInstance()
        val left = f.content()
        val right = f.content(if (selectedPart == null) pending else listOf(selectedPart))
        val type = com.intellij.openapi.fileTypes.FileTypeManager.getInstance().getFileTypeByFileName(f.path.substringAfterLast('/'))
        val request = SimpleDiffRequest(f.label, factory.create(project, left, type),
            factory.create(project, right, type), f.path, if (selectedPart == null) f.op.label + " · " + f.destination else "仅预览选定段落")
        request.putUserData(DiffUserDataKeys.FORCE_READ_ONLY, true)
        if (selectedPart != null) {
            val offset = selectedPart.start + f.parts.filter { it.decision == Decision.ACCEPTED && it.start < selectedPart.start }
                .sumOf { it.replacement.length - (it.end - it.start) }
            request.putUserData(DiffUserDataKeys.SCROLL_TO_LINE, com.intellij.openapi.util.Pair.create(Side.LEFT, left.take(offset).count { it == '\n' }))
        }
        diff.setRequest(request)
    }
}


class ReviewFile(val proposal: Proposal) : LightVirtualFile("Assistant · 审阅修改")

class ReviewProvider : FileEditorProvider, com.intellij.openapi.project.DumbAware {
    override fun accept(project: Project, file: VirtualFile) = file is ReviewFile
    override fun getEditorTypeId() = "dev.luke.assistant.review"
    override fun getPolicy() = FileEditorPolicy.HIDE_DEFAULT_EDITOR
    override fun createEditor(project: Project, file: VirtualFile) = ReviewEditor(project, file as ReviewFile)
}

class ReviewEditor(project: Project, private val review: ReviewFile) : UserDataHolderBase(), FileEditor {
    val view = ReviewPanel(project, review.proposal, this)
    override fun getFile() = review
    override fun getComponent() = view
    override fun getPreferredFocusedComponent() = view
    override fun getName() = "Assistant"
    override fun isModified() = false
    override fun isValid() = review.isValid
    override fun setState(state: FileEditorState) {}
    override fun addPropertyChangeListener(listener: PropertyChangeListener) = view.addPropertyChangeListener(listener)
    override fun removePropertyChangeListener(listener: PropertyChangeListener) = view.removePropertyChangeListener(listener)
    override fun dispose() {}
}
