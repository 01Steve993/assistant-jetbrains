package sandbox

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.components.JBTextArea
import dev.luke.assistant.ChatPanel
import dev.luke.assistant.History
import kotlinx.coroutines.*
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.io.File
import javax.swing.*

private fun walk(root: Component): List<Component> =
    listOf(root) + if (root is Container) root.components.flatMap(::walk) else emptyList()

suspend fun chatTest(project: Project, editor: Editor, report: File) = withContext(Dispatchers.EDT) {
    val panel = ChatPanel(project)

    fun button(name: String) = walk(panel).filterIsInstance<JButton>().first {
        it.text == name || it.accessibleContext.accessibleName == name
    }
    val input = walk(panel).filterIsInstance<JBTextArea>().first()
    fun shown() = walk(panel).filterIsInstance<JTextPane>().joinToString { it.text }
    suspend fun ready() = withTimeout(12000) {
        while (walk(panel).filterIsInstance<JButton>().none { it.text == "发送" && it.isEnabled }) delay(50)
    }
    suspend fun request(text: String) {
        input.text = text
        button("发送").doClick()
        ready()
    }
    try {
        ready()
        fun currentFile(name: String) = walk(panel).filterIsInstance<JLabel>().any { it.text?.trim() == name }
        withTimeout(4000) { while (!currentFile("profile.py")) delay(50) }
        val manager = FileEditorManager.getInstance(project)
        val original = checkNotNull(manager.selectedFiles.firstOrNull())
        fun open(path: String) {
            val file = checkNotNull(LocalFileSystem.getInstance().findFileByPath(project.basePath + "/" + path))
            manager.openTextEditor(OpenFileDescriptor(project,file), true)
        }
        open("data/caller.py")
        withTimeout(4000) { while (!currentFile("caller.py")) delay(50) }
        check(!currentFile("profile.py"))
        open("data/.env")
        delay(250)
        check(!currentFile(".env") && !currentFile("caller.py"))
        manager.openTextEditor(OpenFileDescriptor(project, original),true)
        withTimeout(4000) { while (!currentFile("profile.py")) delay(50) }
        report.appendText("PASS current file follows tabs and ignores private files\n")
        input.text = "逐行解释当前文件，包括语法和调用关系。"
        button("发送").doClick()
        withTimeout(5000) { while ("repo = UserRepository()" !in shown()) delay(40) }
        check(button("停止").isEnabled)
        check(listOf("```", "> **", "###", "---", "**说明").none { it in shown() }) { shown() }
        val codeButton = walk(panel).filterIsInstance<JButton>().first { it.toolTipText == "复制代码" }
        ready()
        check(codeButton in walk(panel)) { "Stream completion replaced the code panel" }
        check("调用" in shown() && "`" !in shown() && "app/profile.py:1" in shown())
        report.appendText("PASS live Markdown before end of stream, unclosed code, quote, rule and nested inline code\n")
        check("引入用户仓库类" in shown() && "|---" !in shown())
        report.appendText("PASS Markdown table header, inline code and body without literal pipe separators\n")
        if (!GraphicsEnvironment.isHeadless()) {
            sidebarChecks(panel, report, "answer")
            button("新建会话").doClick()
            val window = JWindow().apply {
                focusableWindowState = false
                contentPane.add(panel)
                setSize(420, 760)
                isVisible = true
            }
            try {
                val bar = walk(panel).filterIsInstance<JScrollPane>().maxBy { it.height }.verticalScrollBar
                fun atEnd() = bar.value + bar.visibleAmount == bar.maximum
                input.text = "滚动回归"
                button("发送").doClick()
                withTimeout(5000) {
                    while (bar.maximum < bar.visibleAmount + 300 || !atEnd()) delay(20)
                    check(button("停止").isEnabled)
                    val anchor = bar.value - 19
                    bar.value = anchor
                    val before = bar.maximum
                    while (bar.maximum - before < 300) delay(20)
                    check(bar.value == anchor) { "Lost reading position: $anchor -> ${bar.value}" }
                    bar.value = bar.maximum
                    val resumed = bar.maximum
                    while (bar.maximum - resumed < 300 || !atEnd()) delay(20)
                    check(button("停止").isEnabled)
                    ready()
                    while (!atEnd()) delay(20)
                }
                report.appendText("PASS large streamed blocks, one-line scroll pauses follow, bottom resumes through completion\n")
            } finally {
                window.contentPane.remove(panel)
                window.dispose()
            }
        }
        button("新建会话").doClick()
        request("Where is the repository")
        check("data/users.py:1" in shown() && panel.proposal == null) { shown() }
        report.appendText("PASS read-only project question, declaration, references, click targets\n")
        panel.attach(editor)
        request("Check the attached source")
        check("tested reply" in shown()) { shown() }
        walk(panel).filterIsInstance<JButton>().last { it.toolTipText == "重试" }.doClick()
        ready()
        check(shown().split("Check the attached source").size == 2)
        report.appendText("PASS chat with file, streamed response and retry\n")
        val text = editor.document.text
        walk(panel).filterIsInstance<JComboBox<*>>().first { it.accessibleContext.accessibleName == "工作模式" }.selectedIndex = 1
        request("Edit this file")
        check(panel.proposal != null && editor.document.text == text) { shown() }
        check(panel.proposal!!.decide(project,false))
        report.appendText("PASS edit proposal enabled review without modifying file\n")
        withTimeout(5000) {
            while (History(project).load().firstOrNull()?.items?.size != 3) delay(50)
        }
        check(History(project).load().first().editing)
        report.appendText("PASS local history and mode round trip\n")
        request("New test")
        check(panel.proposal?.files?.size == 2 && panel.proposal!!.files.any { it.target == null }) { shown() }
        check(panel.proposal!!.decide(project,false))
        report.appendText("PASS manual context plus automatically discovered file and creation\n")
        request("truncated-edit")
        check(panel.proposal == null && editor.document.text == text)
        input.text = "cancel-stream"
        button("发送").doClick()
        delay(250)
        button("停止").doClick()
        ready()
        check(panel.proposal == null && editor.document.text == text)
        report.appendText("PASS interrupted and token-limited edits created no writable proposal\n")
    } finally { Disposer.dispose(panel) }
}
