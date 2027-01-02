package sandbox

import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.awt.Component
import java.awt.Container
import java.io.File
import java.nio.file.Path
import javax.swing.*

private fun descendants(c: Component): List<Component> =
    listOf(c) + if (c is Container) c.components.flatMap(::descendants) else emptyList()

suspend fun multiTest(project: Project, editor: Editor, root: Path, report: File) {
    val targets = listOf("data/first.py", "app/second.py").map {
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(it)))
    }
    withContext(Dispatchers.EDT) {
        val manager = FileEditorManager.getInstance(project)
        val fdm = FileDocumentManager.getInstance()
        val current = checkNotNull(fdm.getFile(editor.document))
        val sourceBefore = editor.document.text
        val docs = targets.map { checkNotNull(fdm.getDocument(it)) }
        val a = docs[0]
        val b = docs[1]
        check(targets.none { manager.isFileOpen(it) })
        WriteCommandAction.runWriteCommandAction(project) { a.insertString(0, "# unsaved\n") }
        val originals = docs.map { it.text }
        val chat = ChatPanel(project)
        val controls = descendants(chat)
        val send = controls.filterIsInstance<JButton>().first { it.accessibleContext.accessibleName == "发送" }
        suspend fun waitChat() = withTimeout(10000) { while (!send.isEnabled || send.accessibleContext.accessibleName != "发送") delay(40) }
        waitChat()
        controls.filterIsInstance<JButton>().first { it.toolTipText == "新建会话" }.doClick()
        controls.filterIsInstance<JToggleButton>().first { it.text == "编辑" }.doClick()
        composer(controls).text = "调整两个模块的默认值，保留原有注释和手动修改。"
        send.doClick()
        confirmPlan(chat)
        waitChat()
        val live = checkNotNull(chat.proposal) {
            controls.filterIsInstance<JLabel>().joinToString { it.text.orEmpty() }
        }
        check(live.files.size == 2 && live.count == 4) { "Expected 2 files and 4 parts, got ${live.count}" }
        check(docs.map { it.text } == originals && editor.document.text == sourceBefore)
        check(targets.none { manager.isFileOpen(it) })
        report.appendText("PASS zero attachments, automatic search_code and read_file created 4 hunks in 2 unopened files across modules, retained unsaved text and excluded active file\n")
        val owner = Disposer.newDisposable()
        // Headless mode skips the platform's theme registration. Use PyCharm's own plain toolbar UI.
        val uiKey = "Diff.HeaderToolbarPanelUI"
        if (java.awt.GraphicsEnvironment.isHeadless() && UIManager.get(uiKey) == null) {
            UIManager.put(uiKey, "com.intellij.diff.impl.ui.DiffToolbarPlainPanelUI")
        }
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            sidebarChecks(chat, report)
            val link = descendants(chat).filterIsInstance<JButton>().first { it.toolTipText?.startsWith("查看差异") == true }
            link.doClick()
            val review = manager.openFiles.filterIsInstance<ReviewFile>().single()
            check(manager.getEditors(review).any { it is ReviewEditor })
            manager.closeFile(review)
            check(chat.proposal === live && live.count == 4)
            report.appendText("PASS open and close native review editor, preserved pending decisions\n")
        }
        val panel = ReviewPanel(project, live, owner)
        val toolbar = descendants(panel).filterIsInstance<JComponent>().first { it.uiClassID == uiKey }
        checkNotNull(toolbar.ui)
        report.appendText("PASS IDE diff toolbar UI initialized in sandbox\n")
        fun click(label: String) {
            val button = descendants(panel).filterIsInstance<JButton>().first { it.text == label }
            check(button.isEnabled) { "disabled $label" }
            button.doClick()
        }
        val lists = descendants(panel).filterIsInstance<JList<*>>()
        val files = lists.single { it.model.size > 0 && it.model.getElementAt(0) is FileChange }
        files.selectedIndex = live.files.indexOfFirst { it.path == "data/first.py" }
        check((files.selectedValue as FileChange).path == "data/first.py")
        val sections = lists.first { it.accessibleContext.accessibleName == "代码段" }
        sections.selectedIndex = 1
        click("采纳此段")
        check(a.text == originals[0].replace("= 1","= 1000") && b.text == originals[1])
        check(live.count == 3)
        sections.selectedIndex = 1
        click("拒绝此段")
        check(live.count == 2)
        click("全部采纳")
        check(a.text == originals[0].replace("= 1","= 1000") && b.text == originals[1].replace("= 1","= 1000").replace("= 2","= 2000"))
        check(live.count == 0 && live.rejected == 1 && !live.decide(project, true))
        check(editor.document.text == sourceBefore)
        report.appendText("PASS native diff panel: accept hunk, reject hunk, accept remaining; no resurrected edits\n")
        Disposer.dispose(owner)
        Disposer.dispose(chat)
        fun make(firstOnly: Boolean = false): Proposal = Proposal(targets.take(if (firstOnly) 1 else 2).mapIndexed { i, file ->
            val doc = docs[i]
            val snap = Snapshot(file.path, doc.modificationStamp, doc.text, 0, doc.textLength)
            val target = Target(file, doc, snap, DiskVersion.of(file), false)
            FileChange(target, file.name, segments(snap.text, snap.text.replace("a = ", "renamed = ").replace("b = ", "other = ")))
        })
        val baseline = docs.map { it.text }
        val rejected = make()
        fun decisions(proposal: Proposal, vararg names: String) {
            val parent = Disposer.newDisposable()
            try {
                val view = ReviewPanel(project, proposal, parent)
                for (label in names) {
                    val control = descendants(view).filterIsInstance<JButton>().first { it.text == label }
                    check(control.isEnabled)
                    control.doClick()
                }
            } finally { Disposer.dispose(parent) }
        }
        decisions(rejected, "全部拒绝")
        check(rejected.rejected == 4 && docs.map { it.text } == baseline)
        val grouped = make()
        decisions(grouped, "拒绝文件", "采纳文件")
        check(grouped.rejected == 2 && grouped.accepted == 2)
        check(a.text == baseline[0] && b.text.startsWith("renamed = ") && b.text.contains("other = "))
        report.appendText("PASS reject all, reject one file and accept another\n")
        val swap = make(firstOnly = true)
        check(swap.decide(project, true, swap.files[0], swap.files[0].parts.first()))
        check(swap.decide(project, true, swap.files[0], swap.files[0].parts.last()))
        check(a.text == baseline[0].replace("a = ", "renamed = ").replace("b = ", "other = "))
        val newNames = docs.map { it.text }
        fun batch(): Proposal = Proposal(targets.mapIndexed { i, file ->
            val doc = docs[i]
            val snap = Snapshot(file.path, doc.modificationStamp, doc.text, 0, doc.textLength)
            FileChange(Target(file, doc, snap, DiskVersion.of(file), false), file.name,
                segments(snap.text, snap.text.replace("renamed = ", "batch = ")))
        })
        val guard = batch()
        WriteCommandAction.runWriteCommandAction(project) { b.insertString(0, "# manual\n") }
        check(!guard.decide(project, true) && guard.count == 2)
        check(a.text == newNames[0] && b.text == "# manual\n" + newNames[1])
        val policy = batch()
        val ignore = root.resolve(".aiignore").toFile()
        ignore.writeText("app/second.py\n")
        check(!policy.decide(project, true) && a.text == newNames[0])
        ignore.delete()
        report.appendText("PASS shifted offsets, stale second file and changed exclusion prevent partial writes\n")
        val readonly = batch()
        b.setReadOnly(true)
        try {
            check(!readonly.decide(project, true) && a.text == newNames[0])
        } finally { b.setReadOnly(false) }
        report.appendText("PASS read-only target prevented writes to both files\n")
        val beforeBatch = docs.map { it.text }
        val all = batch()
        check(all.decide(project, true) && docs.all { it.text.contains("batch = ") })
        manager.openTextEditor(OpenFileDescriptor(project, targets[0]), true)
        val active = checkNotNull(manager.getSelectedEditor(targets[0]))
        val undo = UndoManager.getInstance(project)
        check(undo.isUndoAvailable(active))
        undo.undo(active)
        check(docs.map { it.text } == beforeBatch)
        manager.openTextEditor(OpenFileDescriptor(project, current), true)
        check(editor.document.text == sourceBefore)
        report.appendText("PASS one IDE undo restored both files including manual and unsaved edits\n")
        fdm.saveDocument(b)
        val external = batch()
        val path = targets[1].toNioPath()
        java.nio.file.Files.writeString(path, "# changed externally on disk\n")
        check(!external.decide(project, true) && docs.map { it.text } == beforeBatch)
        check(java.nio.file.Files.readString(path).startsWith("# changed externally"))
        report.appendText("PASS external change preserved, whole batch declined\n")
    }
    // Consume the simulated external write now. A delayed refresh would cancel an unrelated preview.
    targets[1].refresh(false, false)
}
