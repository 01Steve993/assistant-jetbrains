package sandbox

import com.intellij.openapi.application.EDT
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.awt.Component
import java.awt.Container
import java.awt.event.MouseEvent
import java.awt.event.KeyEvent
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.io.File
import javax.swing.*
import javax.swing.text.StyleConstants

fun composer(controls: List<Component>) = controls.filterIsInstance<JTextPane>().single {
    it.accessibleContext.accessibleName == "输入问题或修改需求"
}

// GUI tests run in a separate IDE process. Use its in-memory clipboard even in graphical mode.
private val sandboxClipboard by lazy {
    val sync = com.intellij.ide.ClipboardSynchronizer.getInstance()
    val memory = sync.javaClass.declaredClasses.single { it.simpleName == "HeadlessClipboardHandler" }
        .getDeclaredConstructor().apply { isAccessible = true }.newInstance()
    val handler = sync.javaClass.getDeclaredField("myClipboardHandler").apply { isAccessible = true }
    handler.set(sync, memory)
    check(handler.get(sync) === memory)
    CopyPasteManager.getInstance()
}

private fun invokeAction(action: AnAction, context: DataContext, data: Transferable? = null) {
    val clipboard = sandboxClipboard
    if (data != null) clipboard.setContents(data)
    action.actionPerformed(AnActionEvent.createEvent(action, context, null, ActionPlaces.KEYBOARD_SHORTCUT, ActionUiKind.NONE, null))
}

private fun JTextPane.paneContext() = SimpleDataContext.builder().add(PlatformCoreDataKeys.CONTEXT_COMPONENT, this).build()

fun JTextPane.ideAction(actionId: String, data: Transferable? = null) {
    invokeAction(checkNotNull(ActionManager.getInstance().getAction(actionId)), paneContext(), data)
}

fun JTextPane.selectByShortcut(mask: Int) {
    val key = KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_A, mask), null)
    invokeAction(ActionUtil.getActions(this).single { key in it.shortcutSet.shortcuts }, paneContext())
}

fun JTextPane.pasteData(text: String, rich: String? = null, format: DataFlavor = DataFlavor.fragmentHtmlFlavor) {
    val data = if (rich == null) StringSelection(text) else object : Transferable {
        override fun getTransferDataFlavors() = arrayOf(DataFlavor.stringFlavor, format)
        override fun isDataFlavorSupported(flavor: DataFlavor) = flavor in transferDataFlavors
        override fun getTransferData(flavor: DataFlavor) = if (flavor == DataFlavor.stringFlavor) text else rich
    }
    check(transferHandler.importData(TransferHandler.TransferSupport(this, data)))
}

suspend fun composerTest(project: Project, editor: Editor, report: File) = withContext(Dispatchers.EDT) {
    val config = settings()
    val panel = ChatPanel(project)
    fun walk(c: Component): List<Component> = listOf(c) + if (c is Container) c.components.flatMap(::walk) else emptyList()
    fun mode(name: String) = walk(panel).filterIsInstance<JToggleButton>().single { it.text == name }.doClick()
    val doc = editor.document
    val file = checkNotNull(FileDocumentManager.getInstance().getFile(doc))
    try {
        withTimeout(6000) {
            while (walk(panel).filterIsInstance<JLabel>().none { it.text?.trim() == file.name }) delay(40)
        }
        val input = composer(walk(panel))
        fun attrs(index: Int) = input.styledDocument.getCharacterElement(index).attributes
        val fileLabel = walk(panel).filterIsInstance<JLabel>().first { it.text?.trim() == file.name }
        fun checkSize() {
            check(input.font.size == fileLabel.font.size) { "Input ${input.font.size} vs file ${fileLabel.font.size}" }
            check(input.text.indices.all { input.styledDocument.getFont(attrs(it)).size == input.font.size })
        }
        val plain = "说明  ABC\n\t下一行"
        val rich = """<p><b style="font-size:36pt;color:red">说明</b> <i>ABC</i></p><pre>下一行</pre>"""
        service<Settings>().loadState(config.copy(pasteWithStyle = false))
        input.pasteData(plain, rich)
        check(input.text == plain && !StyleConstants.isBold(attrs(0)))
        checkSize()
        service<Settings>().loadState(config.copy(pasteWithStyle = true))
        input.selectAll()
        input.pasteData(plain, rich)
        check(input.text == plain && StyleConstants.isBold(attrs(0)) && StyleConstants.isItalic(attrs(4)))
        checkSize()
        mode("编辑")
        check(input.text.isEmpty())
        mode("问答")
        check(input.text == plain && StyleConstants.isBold(attrs(0)))
        input.caretPosition = 2
        input.replaceSelection("新")
        check(!StyleConstants.isBold(attrs(2)))
        input.selectAll()
        input.pasteData("tiny copy", """{\rtf1\ansi\fs68\b tiny\b0  copy}""", DataFlavor("text/rtf;class=java.lang.String"))
        check(input.text == "tiny copy" && StyleConstants.isBold(attrs(0)) && !StyleConstants.isBold(attrs(5))) {
            "RTF emphasis lost"
        }
        checkSize()
        input.selectAll()
        input.ideAction(IdeActions.ACTION_EDITOR_PASTE, StringSelection("  a()\r\n\tb()"))
        check(input.text == "  a()\n\tb()")
        for (mask in listOf(KeyEvent.CTRL_DOWN_MASK, KeyEvent.META_DOWN_MASK)) {
            input.caretPosition = 3
            input.selectByShortcut(mask)
            check(input.selectedText == input.text)
        }
        report.appendText("PASS IDE paste keeps literal lines and Ctrl+A / Cmd+A select the entire draft\n")
        checkSize()
        report.appendText("PASS uniform ${input.font.size}pt font, plain, HTML and RTF paste, indentation, typing and styled draft restore\n")
        editor.selectionModel.setSelection(doc.getLineStartOffset(0), doc.getLineStartOffset(3))
        val selected = checkNotNull(editor.selectionModel.selectedText)
        val context = SimpleDataContext.builder().add(CommonDataKeys.EDITOR, editor).add(CommonDataKeys.PROJECT, project)
        invokeAction(checkNotNull(ActionManager.getInstance().getAction(IdeActions.ACTION_EDITOR_COPY)), context.build())
        input.selectAll()
        input.ideAction(IdeActions.ACTION_EDITOR_PASTE)
        check(input.text == "${file.name}#1-3")
        report.appendText("PASS IDE editor copy and sidebar paste with source still selected\n")
        val copied = checkNotNull(sandboxClipboard.contents)
        check(copied.transferDataFlavors.any { it.humanPresentableName == "CodeTwill selection" }) {
            copied.transferDataFlavors.joinToString { it.humanPresentableName }
        }
        editor.selectionModel.removeSelection()
        input.selectAll()
        check(input.transferHandler.importData(TransferHandler.TransferSupport(input, copied)))
        val label = "${file.name}#1-3"
        check(input.text == label && StyleConstants.isUnderline(attrs(0))) { input.text }
        input.selectAll()
        input.ideAction(IdeActions.ACTION_EDITOR_PASTE)
        check(input.text == label && StyleConstants.isUnderline(attrs(0))) {
            "EditorPaste didn't link. Flattened newlines = ${input.text == selected.replace('\n', ' ')}. Pasted length = ${input.document.length}."
        }
        report.appendText("PASS EditorPaste uses the original copied selection after focus changes\n")
        input.selectAll()
        input.pasteData(selected)
        check(input.text == label)
        report.appendText("PASS native IDE code copy still links after the original editor selection is cleared\n")
        val manager = FileEditorManager.getInstance(project)
        val other = checkNotNull(LocalFileSystem.getInstance().findFileByPath(project.basePath + "/data/caller.py"))
        manager.openTextEditor(OpenFileDescriptor(project, other), true)
        withTimeout(4000) { while (walk(panel).none { it is JLabel && it.text?.trim() == other.name }) delay(40) }
        input.selectAll()
        input.ideAction(IdeActions.ACTION_EDITOR_PASTE)
        check(input.text == label)
        report.appendText("PASS native IDE clipboard keeps the original file and range after switching tabs\n")
        manager.openTextEditor(OpenFileDescriptor(project, file), true)
        withTimeout(4000) { while (walk(panel).none { it is JLabel && it.text?.trim() == file.name }) delay(40) }
        check(attrs(0).getAttribute("source") == "app/${file.name}:1")
        input.replaceSelection(" 请解释")
        check(!StyleConstants.isUnderline(attrs(label.length)))
        input.select(label.lastIndex, label.length)
        input.replaceSelection("9")
        delay(50)
        check(!StyleConstants.isUnderline(attrs(0))) { "Edited link still points to the original selection" }
        editor.selectionModel.setSelection(doc.getLineStartOffset(0), doc.getLineEndOffset(0))
        input.selectAll()
        input.pasteData(checkNotNull(editor.selectionModel.selectedText))
        check(input.text == "${file.name}#1")
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            val original = editor.caretModel.offset
            editor.selectionModel.removeSelection()
            editor.caretModel.moveToOffset(doc.textLength)
            input.setSize(320, 56)
            val point = checkNotNull(input.modelToView2D(2))
            input.dispatchEvent(MouseEvent(input, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0,
                point.x.toInt(), point.centerY.toInt(), 1, false, MouseEvent.BUTTON1))
            withTimeout(4000) { while (editor.caretModel.logicalPosition.line != 0) delay(40) }
            editor.caretModel.moveToOffset(original)
            report.appendText("PASS click on composer reference navigates to the selected line\n")
        }
        editor.selectionModel.setSelection(0, doc.getLineStartOffset(3))
        service<Settings>().loadState(config.copy(pasteAsReference = false))
        input.selectAll()
        input.pasteData(selected)
        check(input.text == selected)
        service<Settings>().loadState(config)
        input.selectAll()
        input.pasteData(selected + "x")
        check(input.text == selected + "x")
        val table = "| 类型 | 数量 |\n| --- | --- |\n| 示例 | 12 |"
        val whole = "## 标题\n\n**说明**\n\n$table"
        input.selectAll()
        input.pasteData(whole, whole, DataFlavor("text/markdown;class=java.lang.String"))
        check(StyleConstants.isBold(attrs(0)))
        input.selectAll()
        check(input.selectedText == "标题\n\n说明\n\n$table") { input.selectedText }
        input.selectAll()
        input.pasteData(table)
        check(input.document.length == 1)
        mode("编辑")
        mode("问答")
        input.selectAll()
        val local = java.awt.datatransfer.Clipboard("table")
        input.transferHandler.exportToClipboard(input, local, TransferHandler.COPY)
        check(local.getData(DataFlavor.stringFlavor) == table)
        service<Settings>().loadState(config.copy(pasteWithStyle = false))
        input.pasteData(table)
        check(input.text == table)
        report.appendText("PASS table paste survives mode switches and copy, plain text keeps the source\n")
        report.appendText("PASS selected code becomes an exact line link, opt-out and unrelated clipboard remain literal\n")
    } finally {
        service<Settings>().loadState(config)
        editor.selectionModel.removeSelection()
        Disposer.dispose(panel)
    }
}
