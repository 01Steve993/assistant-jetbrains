package sandbox

import com.intellij.ide.ui.LafManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import dev.luke.assistant.Backend
import dev.luke.assistant.ChatPanel
import dev.luke.assistant.Profile
import dev.luke.assistant.AUTO_MODEL
import dev.luke.assistant.Effort
import dev.luke.assistant.EffortPicker
import dev.luke.assistant.settings
import dev.luke.assistant.History
import dev.luke.assistant.ModelInfo
import dev.luke.assistant.ModelPicker
import dev.luke.assistant.PriceFields
import dev.luke.assistant.Settings
import com.intellij.openapi.components.service
import kotlinx.coroutines.*
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.datatransfer.DataFlavor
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
        if (text == "New test") confirmPlan(panel)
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
        button("新建会话").doClick()
        val root = File(project.basePath!!)
        input.pasteAttachment(DataFlavor.javaFileListFlavor to listOf(File(root, "app/second.py"), File(root, "app/paste-image.png")))
        input.pasteAttachment(DataFlavor.imageFlavor to screenshot(), DataFlavor.stringFlavor to "clipboard text")
        withTimeout(6000) {
            while (walk(panel).filterIsInstance<JButton>().none { it.accessibleContext.accessibleName == "移除 剪贴板图片 1" }) delay(30)
        }
        check(input.text.isEmpty())
        if (!GraphicsEnvironment.isHeadless()) {
            val window = JWindow().apply {
                focusableWindowState = false
                contentPane.add(panel)
                isVisible = true
            }
            try {
                for (width in listOf(320, 480)) {
                    window.setSize(width, 680)
                    delay(220)
                    val picture = java.awt.image.BufferedImage(width, 680, java.awt.image.BufferedImage.TYPE_INT_RGB)
                    val graphics = picture.createGraphics()
                    try { panel.paint(graphics) } finally { graphics.dispose() }
                    javax.imageio.ImageIO.write(picture, "png", File(report.parentFile, "pasted-files-$width.png"))
                }
            } finally {
                window.contentPane.remove(panel)
                window.dispose()
            }
        }
        request("Inspect pasted images")
        check("Received two images" in shown()) { shown().takeLast(260) }
        check(walk(panel).none { it is JButton && it.text?.contains("剪贴板图片") == true })
        request("Check no image replay")
        check("No image replay" in shown())
        withTimeout(4000) { while (History(project).load().first().items.last().prompt != "Check no image replay") delay(50) }
        val saved = History(project).load().first()
        check(saved.items.first().uploads == 2 && "iVBOR" !in com.google.gson.Gson().toJson(saved))
        report.appendText("PASS both images and file text sent through the sidebar, no image in subsequent question or history\n")
        button("新建会话").doClick()
        for (editing in listOf(false, true)) {
            if (editing) {
                mode("编辑")
                button("新建会话").doClick()
            }
            input.text = "Steer running"
            button("发送").doClick()
            withTimeout(4000) {
                while (!button("补充本轮").isEnabled) delay(10)
                while (History(project).load().firstOrNull()?.items?.lastOrNull()?.checkpoint?.contains("未恢复") != true)
                    delay(20)
            }
            val snapshot = History(project).load().first().items.last()
            check(snapshot.prompt == "Steer running" && !snapshot.complete && snapshot.execution == null)
            input.text = "keep signature"
            button("补充本轮").doClick()
            check(input.text.isEmpty())
            if (!editing) {
                input.text = "Waiting FIFO one"
                button("排队").doClick()
                input.text = "Waiting FIFO two"
                input.actionMap["send"].actionPerformed(null)
                check(input.text.isEmpty() && button("取回").text.contains("2"))
                promptChecks(panel, report, "active-queue", "补充本轮")
            }
            ready()
            withTimeout(8000) {
                while (History(project).load().first().items.last().complete != true) delay(50)
            }
            val journal = History(project).load().first().items
            val amended = journal.first()
            check(amended.prompt.endsWith("keep signature") && amended.rounds == 2 && amended.complete)
            check(amended.metrics!!.traces.first().issue == dev.luke.assistant.RoundIssue.AMENDED)
            check(amended.answer == if (editing) "Revised edit" else "Revised answer")
            check(amended.metrics!!.checks.isNullOrEmpty() && "discard this" !in shown())
            if (!editing) check(journal.drop(1).map { it.prompt } == listOf("Waiting FIFO one", "Waiting FIFO two"))
        }
        mode("问答")
        input.text = "Steer running"
        button("发送").doClick()
        withTimeout(3000) { while (!button("补充本轮").isEnabled) delay(10) }
        input.text = "Waiting FIFO paused"
        button("排队").doClick()
        button("停止").doClick()
        ready()
        button("取回").doClick()
        check(input.text == "Waiting FIFO paused")
        input.text = ""
        delay(300)
        check(History(project).load().first().items.none { it.prompt == "Waiting FIFO paused" })
        report.appendText("PASS live checkpoints, amend before stale command, FIFO sends, no resumed approvals or queue after stop\n")
        button("新建会话").doClick()
        if (!GraphicsEnvironment.isHeadless()) {
            val note = File(report.parentFile, "outside-sample.txt")
            check(root.parentFile == note.parentFile && note.createNewFile())
            note.writeText("read-only fixture 53")
            fun pasteExternal(answer: Int) {
                var handled = false
                val timer = Timer(50) {
                    val dialog = java.awt.Window.getWindows().filterIsInstance<JDialog>()
                        .singleOrNull { it.isShowing && it.title == "添加项目外文件？" } ?: return@Timer
                    val pane = walk(dialog).filterIsInstance<JOptionPane>().single()
                    handled = walk(pane).filterIsInstance<JTextArea>().any { it.text == note.absolutePath }
                    pane.value = if (handled) answer else JOptionPane.CANCEL_OPTION
                }
                timer.start()
                try { input.pasteAttachment(DataFlavor.javaFileListFlavor to listOf(note)) }
                finally { timer.stop() }
                check(handled)
            }
            pasteExternal(JOptionPane.CANCEL_OPTION)
            check(walk(panel).none { it is JLabel && it.text == note.name })
            pasteExternal(JOptionPane.OK_OPTION)
            withTimeout(4500) { while (walk(panel).none { it is JLabel && it.text == note.name }) delay(30) }
            request("Check external text")
            check("Read only received" in shown() && "read-only fixture 53" !in shown())
            report.appendText("PASS external paste cancel and confirm, read-only text excerpt without absolute path\n")
            val config = settings()
            val panelWindow = JWindow().apply {
                contentPane.add(panel)
                setSize(400, 720)
                isVisible = true
            }
            fun dialog(title: String, name: String, open: () -> Unit, inspect: (List<Component>) -> Unit) {
                var handled = false
                val timer = Timer(150) {
                    val window = java.awt.Window.getWindows().filterIsInstance<JDialog>()
                        .singleOrNull { it.isShowing && it.title == title } ?: return@Timer
                    val controls = walk(window)
                    val pane = controls.filterIsInstance<JOptionPane>().single()
                    try {
                        inspect(controls)
                        val picture = java.awt.image.BufferedImage(window.width, window.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
                        val g = picture.createGraphics()
                        try { window.paint(g) } finally { g.dispose() }
                        javax.imageio.ImageIO.write(picture, "png", File(report.parentFile, "$name.png"))
                        handled = true
                    } finally { pane.value = if (handled) JOptionPane.OK_OPTION else JOptionPane.CANCEL_OPTION }
                }
                timer.start()
                try { open() } finally { timer.stop() }
                check(handled) { "Missing dialog $title" }
            }
            try {
                button("新建会话").doClick()
                val picker = walk(panel).filterIsInstance<ModelPicker>().single()
                val mini = "gpt-5.4-mini"
                val main = config.target(true)
                val options = listOf(ModelInfo(main.model), ModelInfo(mini))
                service<Settings>().loadState(config.withPrice(main.copy(model = mini), PriceFields("1", "2", "0.5")))
                delay(700)
                picker.setChoices(options, main.model)
                @Suppress("UNCHECKED_CAST")
                val selector = walk(picker).filterIsInstance<JComboBox<*>>().single() as JComboBox<ModelInfo>
                selector.selectedIndex = 0
                check(settings().target(true).model == AUTO_MODEL)
                request("Route small question")
                check("Light model answered" in shown())
                val vision = setOf("text", "image", "video")
                val features = setOf("tools", "reasoning", "structured_outputs")
                val catalog = listOf(
                    ModelInfo("moonshotai/kimi-k3.2-flash", "MoonshotAI: Kimi K3.2 Flash", inputs = vision, parameters = features),
                    ModelInfo("qwen/qwen4-35b-a3b", "Qwen: Qwen4 35B A3B", inputs = vision, parameters = features),
                    ModelInfo("z-ai/glm-5.4", "Z.ai: GLM 5.4", inputs = vision, parameters = features),
                    ModelInfo("qwen/qwen3.8-omni-flash", "Qwen: Qwen3.8 Omni Flash", inputs = vision + "audio", parameters = features),
                    ModelInfo("qwen/qwen3-coder-next", "Qwen: Qwen3 Coder Next", inputs = setOf("text"), parameters = features - "reasoning")
                )
                val laf = LafManager.getInstance()
                for (theme in listOf(checkNotNull(laf.defaultLightLaf), checkNotNull(laf.defaultDarkLaf))) {
                    laf.setCurrentLookAndFeel(theme, false)
                    laf.updateUI()
                    SwingUtilities.updateComponentTreeUI(panelWindow)
                    delay(150)
                    val suffix = if (theme.isDark) "dark" else "light"
                    dialog("任务用量与耗时", "cache-$suffix", { button("任务用量与耗时").doClick() }) { controls ->
                        val detail = controls.filterIsInstance<JLabel>().joinToString { it.text.orEmpty() } +
                            controls.filterIsInstance<JTextArea>().joinToString { it.text.orEmpty() }
                        check(listOf("20.0%", "0.00001", "自动路由", "未命中 80", "低风险", "首段正文", "首个 Token").all { it in detail }) { detail }
                    }
                    val longCatalog = catalog + (1..16).map { catalog.first().copy(id = "model-$it", name = "Model $it") }
                    picker.setChoices(longCatalog, AUTO_MODEL, accountOnly = true)
                    check(selector.itemCount == longCatalog.size + 1 && picker.acceptsImages == true)
                    selector.showPopup()
                    delay(150)
                    val list = java.awt.Window.getWindows().filter { it.isShowing }.flatMap(::walk)
                        .filterIsInstance<JList<*>>().first { it.isShowing && it.model.size == selector.itemCount &&
                            it.model.getElementAt(0).toString() == "自动" }
                    val pane = SwingUtilities.getAncestorOfClass(JScrollPane::class.java, list) as JScrollPane
                    try {
                        val picture = java.awt.image.BufferedImage(pane.width, pane.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
                        val g = picture.createGraphics()
                        try { pane.paint(g) } finally { g.dispose() }
                        javax.imageio.ImageIO.write(picture, "png", File(report.parentFile, "routing-$suffix.png"))
                        val bar = pane.verticalScrollBar
                        check(list.height > pane.viewport.height && (!bar.isVisible || bar.width == 0)) {
                            "Model popup ${pane.javaClass.name} scrollbar covers ${bar.width}px"
                        }
                        pane.dispatchEvent(java.awt.event.MouseWheelEvent(pane, java.awt.event.MouseEvent.MOUSE_WHEEL,
                            System.currentTimeMillis(), 0, 40, 40, 0, false, java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL, 2, 1))
                        withTimeout(2000) { while (pane.viewport.viewPosition.y == 0) delay(20) }
                        val down = checkNotNull(selector.getActionForKeyStroke(KeyStroke.getKeyStroke("DOWN"))) {
                            "Missing combo Down action: ${selector.registeredKeyStrokes.toList()}"
                        }
                        repeat(selector.itemCount - 1) {
                            down.actionPerformed(java.awt.event.ActionEvent(selector, java.awt.event.ActionEvent.ACTION_PERFORMED, "down"))
                        }
                        check(list.selectedIndex == list.model.size - 1 && list.lastVisibleIndex == list.selectedIndex) {
                            "Combo Down moved to ${list.selectedIndex}, last visible ${list.lastVisibleIndex}"
                        }
                    } finally { selector.hidePopup() }
                }
                selector.selectedIndex = 1
                check(settings().target(true).model == catalog.first().id)
                check(settings().target(false) == config.target(false))
                report.appendText("PASS Auto picker, manual switch, capability badges, cache and savings in both themes\n")
                val levels = listOf(Effort.LOW, Effort.MEDIUM, Effort.HIGH, Effort.XHIGH, Effort.MAX)
                val kimi = catalog.first().copy(effortLevels = levels)
                val glm = catalog[2].copy(effortLevels = listOf(Effort.LOW, Effort.HIGH, Effort.MAX))
                val router = Profile(Backend.OPENROUTER, Backend.OPENROUTER.base, kimi.id)
                service<Settings>().loadState(config.copy(chat = router, dataConsent = false))
                withTimeout(3000) { while (picker.id.isNotEmpty()) delay(30) }
                picker.setChoices(listOf(kimi, glm), kimi.id, accountOnly = true)
                check(effort.isEnabled && (0 until effort.itemCount).map(effort::getItemAt) == listOf(Effort.DEFAULT) + levels)
                effort.selectedItem = Effort.XHIGH
                check(settings().target(true).effort == Effort.XHIGH)
                selector.selectedItem = glm
                withTimeout(3000) { while (effort.itemCount != 4) delay(30) }
                check(effort.selectedItem == Effort.DEFAULT)
                selector.selectedItem = kimi
                withTimeout(3000) { while (effort.selectedItem != Effort.XHIGH) delay(30) }
                report.appendText("PASS OpenRouter sidebar follows the account catalog and restores the chosen effort\n")
            } finally {
                panelWindow.dispose()
                service<Settings>().loadState(config)
            }
        }
    } finally { Disposer.dispose(panel) }
}
