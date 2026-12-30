package sandbox

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import dev.luke.assistant.ChatPanel
import dev.luke.assistant.Effort
import dev.luke.assistant.EffortPicker
import dev.luke.assistant.settings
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
    val input = composer(walk(panel))
    fun shown() = walk(panel).filterIsInstance<JTextPane>().joinToString { it.text }
    fun title() = walk(panel).filterIsInstance<JLabel>().first { it.accessibleContext.accessibleName == "会话标题" }.text
    fun mode(name: String) = walk(panel).filterIsInstance<JToggleButton>().first { it.text == name }.doClick()
    suspend fun ready() = withTimeout(12000) {
        while (walk(panel).filterIsInstance<JButton>().none { it.accessibleContext.accessibleName == "发送" && it.isEnabled }) delay(50)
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
        val effort = walk(panel).filterIsInstance<EffortPicker>().single()
        check(effort.isEnabled && effort.itemCount == 5 && effort.selectedItem == Effort.DEFAULT)
        val fill = settings().target(false)
        effort.selectedItem = Effort.HIGH
        check(settings().target(true).effort == Effort.HIGH)
        val active = checkNotNull(manager.selectedTextEditor)
        active.selectionModel.setSelection(0, active.document.getLineStartOffset(3))
        input.pasteData(checkNotNull(active.selectionModel.selectedText))
        active.selectionModel.removeSelection()
        input.replaceSelection(" 逐行解释当前文件，包括语法和调用关系。")
        check(input.text.startsWith("profile.py#1-3 "))
        button("发送").doClick()
        effort.selectedItem = Effort.LOW
        check(settings().target(true).effort == Effort.LOW && settings().target(false) == fill)
        withTimeout(5000) { while ("repo = UserRepository()" !in shown()) delay(40) }
        check(button("停止").isEnabled)
        check(listOf("```", "> **", "###", "---", "**说明").none { it in shown() }) { shown() }
        val codeButton = walk(panel).filterIsInstance<JButton>().first { it.toolTipText == "复制代码" }
        ready()
        check(codeButton in walk(panel)) { "Stream completion replaced the code panel" }
        val question = walk(panel).filterIsInstance<JTextPane>().single { it.text.startsWith("profile.py#1-3 ") }
        check(javax.swing.text.StyleConstants.isUnderline(question.styledDocument.getCharacterElement(0).attributes))
        check(input.text.isEmpty())
        withTimeout(3000) { while (History(project).load().isEmpty()) delay(50) }
        check(History(project).load().first().items.first().prompt == "app/" + question.text)
        report.appendText("PASS sent question and saved prompt keep a compact line reference, context scoped to selection\n")
        check(title() == "逐行解释 profile.py 的用户资料加载流程" && title() !in shown())
        report.appendText("PASS first streamed Markdown heading becomes the conversation title only\n")
        check("调用" in shown() && "`" !in shown() && "profile.py:1" in shown() && "app/profile.py" !in shown())
        report.appendText("PASS live Markdown before end of stream, unclosed code, quote, rule and nested inline code\n")
        check("引入用户仓库类" in shown() && "|---" !in shown())
        report.appendText("PASS Markdown table header, inline code and body without literal pipe separators\n")
        if (!GraphicsEnvironment.isHeadless()) {
            sidebarChecks(panel, report, "answer")
            open("data/caller.py")
            withTimeout(4000) { while (!currentFile("caller.py")) delay(40) }
            val point = checkNotNull(question.modelToView2D(3))
            question.dispatchEvent(java.awt.event.MouseEvent(question, java.awt.event.MouseEvent.MOUSE_CLICKED,
                System.currentTimeMillis(), 0, point.x.toInt(), point.centerY.toInt(), 1, false, 1))
            withTimeout(4000) {
                while (!currentFile("profile.py") || manager.selectedTextEditor?.caretModel?.logicalPosition?.line != 0) delay(40)
            }
            report.appendText("PASS sent line link opens the original file and first selected line after switching tabs\n")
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
                input.pasteData("请核对表格\n条件\t说明\n不要求梯度\trequires_grad=False\n在 CPU 上\t先调用 .cpu()", "<b>请核对表格</b>")
                for (width in listOf(480, 320, 400)) {
                    window.setSize(width, 760)
                    delay(180)
                    val cells = walk(input).filterIsInstance<JTextPane>().filter { it !== input }
                    check(cells.size == 6 && cells.all { it.isShowing && it.height > 15 })
                    val bounds = SwingUtilities.convertRectangle(cells.last().parent, cells.last().bounds, input)
                    check(bounds.maxX <= input.width && bounds.maxY <= input.height) { "Grid $bounds vs ${input.bounds}" }
                    check(bounds.maxY <= input.parent.height) { "Grid not fully visible at $width: $bounds vs ${input.parent.bounds}, input=${input.bounds} preferred=${input.preferredSize} scroll=${input.parent.parent.preferredSize}" }
                    val image = java.awt.image.BufferedImage(width, 760, java.awt.image.BufferedImage.TYPE_INT_RGB)
                    val g = image.createGraphics()
                    try { panel.paint(g) } finally { g.dispose() }
                    javax.imageio.ImageIO.write(image, "png", File(report.parentFile, "grid-$width.png"))
                }
                button("发送").doClick()
                ready()
                check("表格收到" in shown() && "不要求梯度" in shown() && "\uFFFC" !in shown()) { shown().takeLast(300) }
                report.appendText("PASS visible pasted grid at 320, 400 and 480px, Markdown request and rendered question\n")
                input.text = "未发送的草稿"
                val reply = walk(panel).filterIsInstance<JTextPane>().single { it.text == "表格收到" }
                reply.selectByShortcut(java.awt.event.KeyEvent.CTRL_DOWN_MASK)
                val transcript = checkNotNull(reply.selectedText)
                check(listOf("滚动回归", "import example", "请核对表格", "不要求梯度", "表格收到").all { it in transcript })
                check(input.text !in transcript && input.selectedText == null)
                input.text = ""
                report.appendText("PASS Ctrl+A covers both turns including offscreen code and table but omits the draft\n")
            } finally {
                window.contentPane.remove(panel)
                window.dispose()
            }
        }
        button("新建会话").doClick()
        request("Where is the repository")
        check("users.py:1" in shown() && "data/users.py" !in shown() && panel.proposal == null) { shown() }
        report.appendText("PASS read-only project question, declaration, references, click targets\n")
        report.appendText("PASS reasoning level captured at send, next request uses new level across search rounds\n")
        panel.attach(editor)
        request("Check the attached source")
        check("tested reply" in shown()) { shown() }
        walk(panel).filterIsInstance<JButton>().last { it.toolTipText == "重试" }.doClick()
        ready()
        check(shown().split("Check the attached source").size == 2)
        check(title() == "用户仓库的定义与调用")
        report.appendText("PASS chat with file, streamed response and retry\n")
        val text = editor.document.text
        input.text = "问答草稿"
        mode("编辑")
        check(input.text.isEmpty() && "tested reply" !in shown() && title().isEmpty())
        request("Edit this file")
        check(panel.proposal != null && editor.document.text == text) { shown() }
        check(title() == "补全仓库加载方法")
        val pending = panel.proposal
        input.text = "编辑草稿"
        mode("问答")
        check(input.text == "问答草稿" && "tested reply" in shown() && "Edit this file" !in shown())
        check(panel.proposal == null && title() == "用户仓库的定义与调用")
        mode("编辑")
        check(input.text == "编辑草稿" && panel.proposal === pending && "tested reply" !in shown())
        report.appendText("PASS separate mode transcripts, drafts, first-turn titles and pending review restored\n")
        check(panel.proposal!!.decide(project,false))
        report.appendText("PASS edit proposal enabled review without modifying file\n")
        withTimeout(5000) {
            while (History(project).load().firstOrNull()?.editing != true) delay(50)
        }
        val sessions = History(project).load()
        check(sessions.first().items.size == 1 && sessions.first().title == "补全仓库加载方法")
        check(sessions[1].items.size == 2 && sessions[1].title == "用户仓库的定义与调用")
        check(sessions.all { session -> session.items.all { it.edit == session.editing } })
        val stats = checkNotNull(sessions[1].items.first().metrics)
        check(stats.outcome == "completed" && stats.effort == Effort.LOW && stats.toolCalls == 2)
        check(stats.inputTokens == 200L && stats.outputTokens == 40L && stats.traces.size == 2)
        check(button("任务用量与耗时").text.startsWith("用量"))
        report.appendText("PASS usage and timings in response actions and restored history\n")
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
        withTimeout(5000) {
            while (History(project).load().first().items.last().metrics?.outcome != "cancelled") delay(50)
        }
        report.appendText("PASS interrupted and token-limited edits created no writable proposal\n")
        mode("问答")
        button("新建会话").doClick()
        for (folder in listOf("app", "data")) {
            open("$folder/point.py")
            withTimeout(4000) {
                while (walk(panel).filterIsInstance<JLabel>().none { it.toolTipText?.endsWith("/$folder/point.py") == true }) delay(40)
            }
            val source = checkNotNull(manager.selectedTextEditor)
            source.selectionModel.setSelection(0, source.document.getLineEndOffset(0))
            input.pasteData(checkNotNull(source.selectionModel.selectedText))
            source.selectionModel.removeSelection()
            input.replaceSelection(" ")
        }
        input.replaceSelection("Compare source links")
        val short = "point.py#1 point.py#1 Compare source links"
        check(input.text == short)
        button("发送").doClick()
        ready()
        fun targets(display: String): List<String> {
            val pane = walk(panel).filterIsInstance<JTextPane>().single { it.text == display }
            return Regex("point[.]py").findAll(display).map {
                pane.styledDocument.getCharacterElement(it.range.first).attributes.getAttribute("source") as String
            }.toList()
        }
        val paths = listOf("app/point.py:1", "data/point.py:1")
        check(targets(short) == paths && targets("See point.py:1 and point.py:1.") == paths.reversed())
        mode("编辑")
        mode("问答")
        check(targets(short) == paths)
        manager.openTextEditor(OpenFileDescriptor(project, original),true)
        report.appendText("PASS duplicate basenames keep separate context, navigation targets and restored links\n")
    } finally { Disposer.dispose(panel) }
}
