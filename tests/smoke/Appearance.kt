package sandbox

import com.intellij.ide.ui.LafManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.ConfigurationException
import com.intellij.util.xmlb.XmlSerializer
import dev.luke.assistant.ChatPanel
import dev.luke.assistant.panel
import dev.luke.assistant.TaskMetrics
import dev.luke.assistant.RoundTrace
import dev.luke.assistant.LocalRepair
import dev.luke.assistant.RequestKind
import dev.luke.assistant.CheckKind
import dev.luke.assistant.CheckTrace
import dev.luke.assistant.CheckState
import dev.luke.assistant.RunSite
import dev.luke.assistant.Usage
import dev.luke.assistant.Catalog
import dev.luke.assistant.Backend
import dev.luke.assistant.Config
import dev.luke.assistant.Profile
import dev.luke.assistant.Settings
import dev.luke.assistant.SettingsPage
import dev.luke.assistant.settings
import com.intellij.openapi.components.service
import dev.luke.assistant.Effort
import dev.luke.assistant.EffortPicker
import dev.luke.assistant.ModelInfo
import dev.luke.assistant.ModelPicker
import kotlinx.coroutines.delay
import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.awt.event.InputMethodEvent
import java.awt.event.MouseEvent
import javax.swing.text.Position
import java.text.AttributedString
import javax.imageio.ImageIO
import javax.swing.*

private fun all(c: Component): List<Component> =
    listOf(c) + if (c is Container) c.components.flatMap(::all) else emptyList()

private suspend fun crossBlockSelection(panel: ChatPanel, report: File) {
    val panes = all(panel).filterIsInstance<JTextPane>()
    val heading = panes.single { it.text.startsWith("什么时候") }
    val intro = panes.single { it.text.startsWith(".numpy()") }
    val header = panes.single { it.text == "条件" }
    val cell = panes.single { it.text.startsWith("先调用") }
    val after = panes.single { it.text.startsWith("本例") }
    fun drag(from: JTextPane, start: Int, to: JTextPane, end: Int, via: List<JTextPane> = emptyList()) {
        check(!from.dragEnabled)
        fun send(id: Int, pane: JTextPane, index: Int) {
            val rect = pane.modelToView2D(index)
            val p = SwingUtilities.convertPoint(pane, rect.x.toInt() + 1, rect.centerY.toInt(), from)
            from.dispatchEvent(MouseEvent(from, id, System.currentTimeMillis(), MouseEvent.BUTTON1_DOWN_MASK,
                p.x, p.y, 1, false, MouseEvent.BUTTON1))
        }
        send(MouseEvent.MOUSE_PRESSED, from, start)
        for (pane in via) send(MouseEvent.MOUSE_DRAGGED, pane, 1)
        send(MouseEvent.MOUSE_DRAGGED, to, end)
        send(MouseEvent.MOUSE_RELEASED, to, end)
    }
    drag(heading, 0, heading, 4)
    check(heading.caret.isSelectionVisible && heading.selectedText == "什么时候")
    drag(heading, 0, heading, 0)
    drag(intro, 0, intro, 8)
    check(intro.caret.isSelectionVisible && intro.selectedText == ".numpy()")
    drag(intro, 0, intro, 0)
    val table = "条件\t说明\n不要求梯度\trequires_grad=False\n在 CPU 上\t先调用 .cpu()"
    val expected = heading.text.drop(2) + "\n" + intro.text + "\n" + table + "\n本例"
    drag(heading, 2, after, 2, listOf(intro, header, cell, header, heading, intro, cell))
    check(heading.caret.isSelectionVisible && heading.selectedText == expected) {
        "Forward drag: ${heading.selectedText} in ${panel.bounds}. " + listOf(heading, intro, header, cell, after).joinToString {
            SwingUtilities.convertRectangle(it.parent, it.bounds, panel).toString()
        }
    }
    check(cell.caret.isSelectionVisible && cell.selectedText == cell.text)
    heading.ideAction(IdeActions.ACTION_EDITOR_COPY)
    val input = composer(all(panel))
    val current = settings()
    service<Settings>().loadState(current.copy(pasteWithStyle = true))
    input.selectAll()
    input.ideAction(IdeActions.ACTION_EDITOR_PASTE)
    input.selectAll()
    val markdown = "| 条件 | 说明 |\n| --- | --- |\n| 不要求梯度 | requires_grad=False |\n| 在 CPU 上 | 先调用 .cpu() |"
    check(input.selectedText == expected.replace(table, markdown)) { "Missing pasted table: ${input.selectedText}" }
    input.caretPosition = input.document.length
    delay(100)
    repeat(4) { layoutTree(panel) }
    val attrs = input.styledDocument.getCharacterElement(0).attributes
    check(javax.swing.text.StyleConstants.isBold(attrs) && input.styledDocument.getFont(attrs).size == input.font.size)
    service<Settings>().loadState(current)
    report.appendText("PASS rich reply copy keeps heading emphasis, table text and composer size\n")
    val image = BufferedImage(panel.width, panel.height, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try { panel.paint(g) } finally { g.dispose() }
    ImageIO.write(image, "png", File(report.parentFile, "selection.png"))
    val grid = all(input).filterIsInstance<JTextPane>().filter { it !== input }
    check(grid.size == 6 && grid.all { it.isShowing && it.width > 50 && it.height > 12 }) {
        "Table layout: " + input.text + all(input).joinToString { it.javaClass.simpleName + it.bounds }
    }
    input.selectAll()
    input.pasteData(markdown)
    input.selectAll()
    check(input.selectedText == markdown && input.document.length == 1)
    input.replaceSelection("")
    drag(heading, 0, heading, 2)
    check(cell.selectedText == null && heading.selectedText == "什么")
    drag(after, 2, heading, 2, listOf(cell, header, intro))
    check(after.selectedText == expected) { "Backward drag: ${after.selectedText}" }
    drag(after, 0, after, 0)
    drag(header, 0, cell, cell.document.length)
    check(header.selectedText == table) { "Table drag: ${header.selectedText}" }
    drag(header, 0, header, 0)
    val code = panes.single { it.text.startsWith("from data.users") }
    drag(code, 5, intro, 8)
    check(code.selectedText.startsWith("data.users") && code.selectedText.endsWith("\n${heading.text}\n.numpy()"))
    drag(code, 0, code, 0)
    cell.ideAction(IdeActions.ACTION_SELECT_ALL)
    val whole = checkNotNull(cell.selectedText)
    check(listOf(heading.text, table, intro.text, after.text, code.text, "profile.py#1-3").all { it in whole }) { whole }
    check(input.selectedText == null && !whole.contains("发送"))
    for (mask in listOf(KeyEvent.CTRL_DOWN_MASK, KeyEvent.META_DOWN_MASK)) {
        cell.caretPosition = 0
        cell.selectByShortcut(mask)
        cell.ideAction(IdeActions.ACTION_EDITOR_COPY)
        check(CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor) == whole)
    }
    report.appendText("PASS IDE Select All from a table cell selects the full transcript and excludes the composer\n")
    report.appendText("PASS heading, prose and table drag selection in both directions with tab-separated cells\n")
}

private fun selectionCheck(pane: JTextPane, report: File) {
    val target = "NumPy 数组"
    val start = pane.text.indexOf(target)
    val end = start + target.length
    fun box(i: Int) = pane.modelToView2D(i)
    fun drag(x1: Int, x2: Int) {
        fun mouse(id: Int, x: Int) = MouseEvent(pane, id, System.currentTimeMillis(), MouseEvent.BUTTON1_DOWN_MASK,
            x, box(start).centerY.toInt(), 1, false, MouseEvent.BUTTON1)
        pane.dispatchEvent(mouse(MouseEvent.MOUSE_PRESSED, x1))
        pane.dispatchEvent(mouse(MouseEvent.MOUSE_DRAGGED, x2))
        pane.dispatchEvent(mouse(MouseEvent.MOUSE_RELEASED, x2))
    }
    pane.setSize(1000, 200)
    val width = box(end).x.toInt()
    for (w in width - 8..width + 90) {
        pane.setSize(w, 200)
        if (box(end).y > box(end - 1).centerY) break
    }
    check(box(end).y > box(end - 1).centerY) { "Expected a wrap after $target" }
    val left = box(start).x.toInt() + 2
    val right = pane.ui.modelToView2D(pane, end, Position.Bias.Backward).x.toInt()
    report.appendText("Wrapped line end at $end, last char ${box(end-1).x}..$right, width ${pane.width}\n")
    drag(left, right - 1)
    check(pane.selectedText == target) { "Forward drag got ${pane.selectedText}" }
    drag(right + 2, left)
    check(pane.selectedText == target) { "Reverse drag got ${pane.selectedText}" }
    drag(left, box(end-1).x.toInt() + 1)
    check(pane.selectedText == target.dropLast(1))
    report.appendText("PASS mixed script text selection in both directions through last wrapped glyph\n")
    pane.styledDocument.insertString(end, "\n", null)
    pane.setSize(1000, 200)
    drag(left, box(end).x.toInt() + 3)
    check(pane.selectedText == target) { "Hard line break got ${pane.selectedText}" }
    report.appendText("PASS selection at a hard line break excludes the newline\n")
}

private val longKey = "synthetic-key-".repeat(24)

private fun layoutTree(node: Container) {
    node.doLayout()
    node.components.filterIsInstance<Container>().forEach(::layoutTree)
}

suspend fun sharedModelDiscovery(report: File) {
    val config = settings()
    val noFill = config.chat.address + "/no-fill"
    val page = SettingsPage()
    try {
        service<Settings>().loadState(config.copy(fill = Profile(Backend.COMPATIBLE, noFill, "")))
        val form = page.createComponent()
        page.reset()
        val controls = all(form)
        val box = controls.filterIsInstance<JComboBox<*>>().single { it.accessibleContext.accessibleName == "行内补全模型" }
        val status = controls.filterIsInstance<JLabel>()
        kotlinx.coroutines.withTimeout(4500) { while (status.none { it.text?.contains("无可用补全模型") == true }) delay(50) }
        check(box.itemCount == 0)
        controls.filterIsInstance<JTextField>().single { it.text == noFill }.text = config.chat.address
        kotlinx.coroutines.withTimeout(4500) { while (box.itemCount != 2) delay(50) }
        check(status.any { it.text?.contains("可选 2 个补全模型") == true })
        box.selectedIndex = 1
        page.apply()
        check(settings().fill.model == "another" && settings().chat == config.chat)
        report.appendText("PASS no eligible models distinguished from shared-key auto-discovery and independent selection\n")
    } finally {
        page.disposeUIResources()
        service<Settings>().loadState(config)
    }
}

fun verifyServices(page: SettingsPage, form: JComponent, report: File) {
    val config = Config(chat = Profile(Backend.COMPATIBLE, Backend.COMPATIBLE.base, "gpt-5.4"),
        fill = Profile(Backend.COMPATIBLE, "https://example.org/v1", "custom-model"))
    service<Settings>().loadState(config)
    page.reset()
    check(!page.isModified)
    val controls = all(form)
    val shortcuts = controls.filterIsInstance<JLabel>().single { it.text?.contains("逐行采纳") == true }
    check("全部采纳" in shortcuts.text && "未绑定" !in shortcuts.text)
    val limit = controls.filterIsInstance<JTextField>().single { it.accessibleContext.accessibleName == "行内补全 Token 上限" }
    val adaptive = controls.filterIsInstance<JCheckBox>().single { it.text == "按上下文自动调低" }
    check(limit.text == "512" && adaptive.isSelected)
    for (invalid in listOf("", "0", "-1", "abc", "4097")) {
        limit.text = invalid
        check(page.isModified && runCatching { page.apply() }.exceptionOrNull() is ConfigurationException)
        check(settings() == config)
    }
    page.reset()
    check(!page.isModified && limit.text == "512")
    limit.text = "384"
    adaptive.doClick()
    page.apply()
    check(!page.isModified && limit.text == "384" && !adaptive.isSelected)
    check(settings() == config.copy(configured = true, adaptiveFill = false, fillTokenLimit = 384))
    val persisted = XmlSerializer.serialize(settings())
    check(XmlSerializer.deserialize(persisted, Config::class.java) == settings())
    service<Settings>().loadState(config)
    page.reset()
    report.appendText("PASS inline token settings validate, save, reset and survive IDE XML serialization\n")
    val nextEdits = controls.filterIsInstance<JCheckBox>().single { it.text.startsWith("智能预测下一处编辑") }
    check(nextEdits.isSelected && "20" in nextEdits.text)
    nextEdits.doClick()
    check(page.isModified)
    page.apply()
    check(!page.isModified && !settings().nextEdits)
    check(!XmlSerializer.deserialize(XmlSerializer.serialize(settings()), Config::class.java).nextEdits)
    service<Settings>().loadState(config)
    page.reset()
    check(nextEdits.isSelected && !page.isModified)
    report.appendText("PASS next-edit request preference persists and resets independently\n")
    val styled = checkNotNull(controls.filterIsInstance<JCheckBox>().find { it.text == "粘贴时保留文本样式" }) {
        "Missing composer paste preference"
    }
    val references = controls.filterIsInstance<JCheckBox>().single { it.text == "将复制的项目代码粘贴为行号链接" }
    check(styled.isSelected && references.isSelected)
    styled.doClick()
    references.doClick()
    check(page.isModified)
    page.apply()
    check(!page.isModified && !styled.isSelected && !references.isSelected)
    check(XmlSerializer.deserialize(XmlSerializer.serialize(settings()), Config::class.java) == settings())
    service<Settings>().loadState(config)
    page.reset()
    check(styled.isSelected && references.isSelected)
    report.appendText("PASS paste settings persist and reset independently\n")
    val services = controls.filterIsInstance<JComboBox<*>>().filter { it.itemCount > 0 && it.getItemAt(0).toString() == "DeepSeek" }
    check(services.map { it.selectedItem.toString() } == listOf("OpenAI", "自定义"))
    val fields = controls.filterIsInstance<JTextField>().filter { it.text.startsWith("https://") }
    check(fields.map { it.text } == listOf(config.chat.address, config.fill.address))
    check(!fields[0].isEditable && fields[1].isEditable)
    val secrets = controls.filterIsInstance<JPasswordField>()
    check(secrets.size == 2)
    val root = JRootPane()
    root.contentPane.add(form)
    for (width in listOf(480, 720)) {
        root.setSize(width, 850)
        repeat(4) { layoutTree(root) }
        val emptyWidth = form.preferredSize.width
        val bounds = secrets.map { it.bounds }
        secrets.forEach { it.text = longKey }
        repeat(4) { layoutTree(root) }
        check(form.preferredSize.width == emptyWidth) { "API keys expanded settings from $emptyWidth to ${form.preferredSize.width}" }
        check(secrets.map { it.bounds } == bounds)
        check(secrets.all { it.echoCharIsSet() && it.password.contentEquals(longKey.toCharArray()) })
        val input = SwingUtilities.convertRectangle(limit.parent, limit.bounds, root)
        check(shortcuts.width >= shortcuts.preferredSize.width)
        val toggle = SwingUtilities.convertRectangle(adaptive.parent, adaptive.bounds, root)
        check(input.width >= limit.getFontMetrics(limit.font).stringWidth("4096") + limit.insets.left + limit.insets.right)
        check(input.maxX <= toggle.x && toggle.maxX <= width && toggle.width >= adaptive.preferredSize.width)
        for ((i, picker) in services.withIndex()) {
            val address = fields[i]
            val secret = secrets[i]
            val box = SwingUtilities.convertRectangle(picker.parent, picker.bounds, root)
            val base = SwingUtilities.convertRectangle(address.parent, address.bounds, root)
            val key = SwingUtilities.convertRectangle(secret.parent, secret.bounds, root)
            check(key.x == base.x && key.width == base.width) { "Key $key address $base" }
            check(box.x == base.x && box.width == base.width && box.width >= 150 && box.maxX <= width) { "Service $box address $base" }
        }
        val image = BufferedImage(width, 850, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try { root.printAll(g) } finally { g.dispose() }
        ImageIO.write(image, "png", File(report.parentFile, "services-$width.png"))
        secrets.forEach { it.text = "" }
    }
    check(!page.isModified)
    report.appendText("PASS long masked API keys preserve the full value and settings width at 480 and 720px\n")
    val fill = controls.filterIsInstance<ModelPicker>().last()
    val fillModels = all(fill).filterIsInstance<JComboBox<*>>().single()
    val strength = controls.filterIsInstance<EffortPicker>().single()
    val window = controls.filterIsInstance<JTextField>().single { it.accessibleContext.accessibleName == "上下文长度" }
    check(!strength.isVisible && window.text == "32768")
    for (value in listOf("4095", "2097153", "")) {
        window.text = value
        check(runCatching { page.apply() }.exceptionOrNull() is ConfigurationException && settings() == config)
    }
    window.text = "64000"
    val models = Catalog.openAIModels(Catalog.parse("""{"data":[{"id":"gpt-image-1"},{"id":"gpt-6.3-astra"},
        {"id":"text-embedding-3-large"},{"id":"gpt-4o-mini"},{"id":"gpt-4o-audio-preview"}]}""", Backend.COMPATIBLE))
    services.last().selectedIndex = 1
    check(fill.setChoices(models, "") == 2 && fillModels.itemCount == 2 && fill.id == "gpt-6.3-astra")
    check(strength.isVisible && strength.selectedItem == Effort.LOW)
    strength.selectedItem = Effort.HIGH
    fill.setChoices(models, fill.id, preserve = true)
    check(strength.selectedItem == Effort.HIGH)
    page.apply()
    check(!page.isModified && strength.selectedItem == Effort.HIGH && settings().target(true).effort == Effort.DEFAULT)
    check(settings().window(settings().target(true)) == 64000)
    check(XmlSerializer.deserialize(XmlSerializer.serialize(settings()), Config::class.java) == settings())
    fill.setChoices(models, fill.id)
    repeat(3) { layoutTree(root) }
    val thinking = BufferedImage(root.width, root.height, BufferedImage.TYPE_INT_RGB)
    val pen = thinking.createGraphics()
    try { root.printAll(pen) } finally { pen.dispose() }
    ImageIO.write(thinking, "png", File(report.parentFile, "inline-effort.png"))
    fillModels.selectedIndex = 1
    check(fill.id == "gpt-4o-mini" && !strength.isVisible)
    report.appendText("PASS inline effort minimum, hide, reload and independent saved context window\n")
    fill.setChoices(models, fill.id, preserve = true)
    check(fill.id == "gpt-4o-mini")
    repeat(3) { layoutTree(root) }
    val screenshot = BufferedImage(root.width, root.height, BufferedImage.TYPE_INT_RGB)
    val graphics = screenshot.createGraphics()
    try { root.printAll(graphics) } finally { graphics.dispose() }
    ImageIO.write(screenshot, "png", File(report.parentFile, "openai-fill.png"))
    val responses = Catalog.openAIModels(listOf("gpt-5.5-pro-2026-04-23", "gpt-5.3-codex", "gpt-audio").map { ModelInfo(it) })
    check(fill.setChoices(responses, "gpt-5.5-pro-2026-04-23") == 2 && strength.selectedItem == Effort.MEDIUM)
    fillModels.selectedIndex = 1
    check(fill.id == "gpt-5.3-codex" && strength.selectedItem == Effort.LOW)
    report.appendText("PASS Responses Pro and Codex effort levels, audio excluded from inline completion\n")
    val native = listOf(ModelInfo("blocked", fim = false), ModelInfo("native", fim = true), ModelInfo("unknown"))
    check(fill.setChoices(native, "blocked", preserve = true) == 2 && fill.id == "native")
    check(fill.setChoices(native.take(1), "blocked", preserve = true) == 0 && fillModels.itemCount == 0)
    service<Settings>().loadState(config)
    page.reset()
    report.appendText("PASS OpenAI text choices, selection restore and native or unknown completion capabilities\n")
    val chat = services.first()
    val options = (0 until chat.itemCount).map { chat.getItemAt(it).toString() }
    for (backend in listOf(Backend.BAILIAN, Backend.OPENROUTER)) {
        chat.selectedIndex = options.indexOf(backend.label)
        check(fields.first().text == backend.base && fields.first().isEditable == (backend == Backend.BAILIAN))
        val profile = Profile(backend, backend.base, "model")
        service<Settings>().loadState(config.copy(chat = profile))
        page.reset()
        check(!page.isModified && chat.selectedItem.toString() == backend.label)
        if (backend == Backend.OPENROUTER) {
            val picker = controls.filterIsInstance<ModelPicker>().first()
            val selector = all(picker).filterIsInstance<JComboBox<*>>().single()
            check(selector.itemCount == 0 && picker.id.isEmpty())
            check(!controls.filterIsInstance<JButton>().first { it.text == "高级…" }.isEnabled)
            val allowed = listOf(ModelInfo("account/one"), ModelInfo("account/two"))
            picker.setChoices(allowed, "old/blocked", preserve = true, accountOnly = true)
            check(picker.id.isEmpty() && selector.itemCount == 3 && selector.selectedIndex == -1)
            check(selector.getItemAt(0).toString() == "自动" && (1..2).map { selector.getItemAt(it) } == allowed)
            picker.setChoices(allowed, "account/two", preserve = true, accountOnly = true)
            check(picker.id == "account/two")
            picker.setChoices(emptyList(), "account/two", preserve = true, accountOnly = true)
            check(picker.id.isEmpty() && selector.itemCount == 0)
            val public = allowed.map { it.copy(publicCatalog = true) }
            picker.setChoices(public, "", accountOnly = true)
            check(picker.id.isEmpty() && selector.itemCount == 2 && selector.selectedIndex == -1)
            report.appendText("PASS OpenRouter catalog hides unavailable preferences and avoids automatic public choices\n")
            val entry = ModelInfo("account/code", fim = false, chatFill = true,
                effortLevels = listOf(Effort.HIGH, Effort.LOW, Effort.NONE), parameters = setOf("reasoning", "max_tokens"))
            val same = Profile(backend, backend.base, entry.id)
            service<Settings>().loadState(config.copy(chat = same, fill = same))
            page.reset()
            check(!page.isModified && !secrets.last().isEnabled && services.last().selectedItem.toString() == backend.label)
            check(!controls.filterIsInstance<JButton>().last { it.text == "高级…" }.isEnabled)
            picker.setChoices(listOf(entry), entry.id, accountOnly = true)
            fill.setChoices(listOf(entry), entry.id, accountOnly = true)
            check(strength.isVisible && strength.selectedItem == Effort.NONE && !page.isModified)
            strength.selectedItem = Effort.HIGH
            page.apply()
            val stored = XmlSerializer.deserialize(XmlSerializer.serialize(settings()), Config::class.java)
            check(stored.target(true).keyId == stored.target(false).keyId)
            check(stored.target(true).effort == Effort.DEFAULT && stored.target(false).effort == Effort.HIGH)
            fill.setChoices(listOf(entry.copy(effortLevels = listOf(Effort.LOW))), entry.id, accountOnly = true)
            check(strength.selectedIndex == -1 && strength.isEnabled)
            check(runCatching { page.apply() }.exceptionOrNull() is ConfigurationException)
            fill.setChoices(emptyList(), entry.id, preserve = true, accountOnly = true)
            check(fill.id.isEmpty() && fillModels.itemCount == 0)
            report.appendText("PASS OpenRouter one-key chat-style fill, independent effort and revoked levels\n")
        }
    }
    service<Settings>().loadState(config)
    page.reset()
    report.appendText("PASS Bailian and OpenRouter addresses, selection and restore\n")
    services.first().selectedIndex = services.first().itemCount - 1
    check(fields.first().isEditable && fields.first().text.isEmpty())
    services.first().selectedIndex = 1
    check(!fields.first().isEditable && fields.first().text == Backend.COMPATIBLE.base)
    page.reset()
    check(!page.isModified)
    root.contentPane.remove(form)
    report.appendText("PASS official and custom services, full-width chat and completion selectors, stored endpoints restored\n")
}

fun verifySetup(report: File) {
    val panel = com.intellij.ui.components.JBScrollPane(
        dev.luke.assistant.QuickSetup(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)) {}
    ).apply {
        border = com.intellij.util.ui.JBUI.Borders.empty(3, 9, 8, 9)
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }
    val root = JRootPane()
    root.contentPane.add(panel)
    for (width in listOf(320, 400, 480)) {
        root.setSize(width, 720)
        repeat(4) { layoutTree(root) }
        val controls = all(panel)
        val key = controls.filterIsInstance<JPasswordField>().single()
        val emptyBounds = key.bounds
        key.text = longKey
        repeat(3) { layoutTree(root) }
        check(key.bounds == emptyBounds && key.password.contentEquals(longKey.toCharArray()))
        key.text = ""
        val address = controls.filterIsInstance<JTextField>().single { it.text == "https://api.deepseek.com" }
        val confirm = controls.filterIsInstance<JButton>().single { it.text == "同意并启用 CodeTwill" }
        val provider = controls.filterIsInstance<JComboBox<*>>().first()
        provider.selectedIndex = 1
        check(provider.selectedItem.toString() == "OpenAI" && address.text == Backend.COMPATIBLE.base && !address.isEditable)
        for (backend in listOf(Backend.BAILIAN, Backend.OPENROUTER)) {
            provider.selectedIndex = (0 until provider.itemCount).first { provider.getItemAt(it).toString() == backend.label }
            check(address.text == backend.base && !confirm.isEnabled)
            val inline = controls.filterIsInstance<ModelPicker>().last()
            check(inline.isVisible == (backend == Backend.OPENROUTER))
            repeat(3) { layoutTree(root) }
            if (width == 320 && backend == Backend.BAILIAN) {
                val image = BufferedImage(width, 720, BufferedImage.TYPE_INT_RGB)
                val g = image.createGraphics()
                try { root.printAll(g) } finally { g.dispose() }
                ImageIO.write(image, "png", File(report.parentFile, "bailian-320.png"))
            }
        }
        provider.selectedIndex = provider.itemCount - 1
        check(provider.selectedItem.toString() == "自定义" && address.text.isEmpty() && address.isEditable)
        provider.selectedIndex = 0
        check(!address.isEditable && address.text == Backend.DEEPSEEK.base)
        for (item in listOf(provider, address, key, confirm)) {
            val bounds = SwingUtilities.convertRectangle(item.parent,item.bounds,root)
            check(bounds.width >= 170 && bounds.x >= 0 && bounds.maxX <= width && bounds.maxY <= 720) {
                "Setup field ${item.javaClass} at $width: $bounds"
            }
        }
        check(!confirm.isEnabled)
        report.appendText("PASS setup field widths and explicit consent button at ${width}px\n")
    }
    root.contentPane.remove(panel)
}

suspend fun sidebarChecks(panel: ChatPanel, report: File, prefix: String = "review") {
    val laf = LafManager.getInstance()
    val initial = laf.currentUIThemeLookAndFeel
    val input = composer(all(panel))
    val selector = all(panel).filterIsInstance<JComboBox<*>>().first { it.accessibleContext.accessibleName == "对话模型" }
    kotlinx.coroutines.withTimeout(5000) { while (selector.itemCount != 3) delay(60) }
    check(selector.getItemAt(0).toString() == "自动")
    val current = dev.luke.assistant.settings()
    val depth = all(panel).filterIsInstance<EffortPicker>().single()
    val title = all(panel).filterIsInstance<JLabel>().single { it.accessibleContext.accessibleName == "会话标题" }
    val levels = JList<Effort>()
    for (level in Effort.entries) {
        for (index in listOf(-1, 0)) {
            val label = depth.renderer.getListCellRendererComponent(levels, level, index, false, false) as JLabel
            check(label.text == level.label)
        }
    }
    check(depth.accessibleContext.accessibleName == "思考深度")
    report.appendText("PASS depth selector and menu show just the level and retain an accessible name\n")
    val editing = all(panel).filterIsInstance<JToggleButton>().single { it.text == "编辑" }.isSelected
    check(editing == (prefix == "review"))
    selector.selectedIndex = 2
    val updated = dev.luke.assistant.settings()
    check(updated.forMode(editing).model == "another" && updated.fill == current.fill)
    if (editing) check(updated.target(true) == current.target(true))
    kotlinx.coroutines.withTimeout(2000) { while (depth.isEnabled) delay(30) }
    selector.selectedIndex = 1
    kotlinx.coroutines.withTimeout(2000) { while (!depth.isEnabled) delay(30) }
    check(depth.selectedItem == current.forMode(editing).effort)
    report.appendText("PASS reasoning selector disabled on unknown model and restored on return\n")
    report.appendText("PASS model list loaded and switched without changing completion model\n")
    val root = JRootPane()
    root.contentPane.add(panel)
    root.setSize(320, 760)
    repeat(4) { layoutTree(root) }
    val viewport = input.parent as JViewport
    input.text = ""
    input.pasteData("long_identifier".repeat(80))
    delay(100)
    repeat(4) { layoutTree(root) }
    val line = input.getFontMetrics(input.font).height
    val padding = input.insets.top + input.insets.bottom
    check(input.width == viewport.width && input.height > viewport.height)
    check(viewport.height in (7 * line)..(8 * line + padding)) { "Composer height ${viewport.height}, line $line" }
    report.appendText("PASS long pasted identifiers wrap and scroll inside an eight-line composer at 320px\n")
    input.text = "请继续检查这个跨模块需求，补充错误处理和覆盖边界条件的单元测试。"
    for (theme in listOf(checkNotNull(laf.defaultLightLaf), checkNotNull(laf.defaultDarkLaf))) {
        laf.setCurrentLookAndFeel(theme,false)
        laf.updateUI()
        SwingUtilities.updateComponentTreeUI(root)
        delay(150)
        if (prefix == "answer") metricDetails(report, if (theme.isDark) "dark" else "light")
        for (w in listOf(320,400,480)) {
            root.setSize(w,760)
            repeat(4) { layoutTree(root) }
            val bar = all(panel).filterIsInstance<JScrollPane>().maxBy { it.height }.verticalScrollBar
            val name = prefix + "-" + (if (theme.isDark) "dark" else "light") + "-$w"
            if (w == 400 && prefix == "answer") {
                bar.value = 0
                layoutTree(root)
                val top = BufferedImage(w,760,BufferedImage.TYPE_INT_RGB)
                val g = top.createGraphics()
                try { root.printAll(g) } finally { g.dispose() }
                ImageIO.write(top, "png", File(report.parentFile, "$name-top.png"))
            }
            bar.value = bar.maximum
            layoutTree(root)
            val image = BufferedImage(w,760,BufferedImage.TYPE_INT_RGB)
            val graphics = image.createGraphics()
            try { root.printAll(graphics) } finally { graphics.dispose() }
            ImageIO.write(image,"png",File(report.parentFile,"$name.png"))
            val metrics = all(panel).filterIsInstance<JButton>().last { it.accessibleContext.accessibleName == "任务用量与耗时" }
            val action = SwingUtilities.convertRectangle(metrics.parent, metrics.bounds, root)
            check(action.x >= 0 && action.maxX <= w && action.height > 0) { "Clipped metrics at $w: $action" }
            val send = all(panel).filterIsInstance<JButton>().first { it.accessibleContext.accessibleName == "发送" }
            val pos = SwingUtilities.convertRectangle(send.parent,send.bounds,root)
            check(pos.x >= 0 && pos.x + pos.width <= w && pos.y + pos.height <= 760 && pos.height > 0)
            val model = all(panel).filterIsInstance<JComboBox<*>>().first { it.accessibleContext.accessibleName == "对话模型" }
            val tabs = all(panel).filterIsInstance<JToggleButton>().filter { it.text == "问答" || it.text == "编辑" }
            val labels = all(panel).filterIsInstance<JLabel>()
            val author = labels.first { it.text == if (editing) "你 · 编辑" else "你" }
            val assistant = labels.first { it.text == "CodeTwill" }
            check(author.font == assistant.font && author.font.isBold && input.font.size == author.font.size)
            check(tabs.size == 2 && tabs.single { it.isSelected }.text == if (prefix == "answer") "问答" else "编辑")
            val add = all(panel).filterIsInstance<JButton>().first { it.accessibleContext.accessibleName == "新建会话" }
            val actions = SwingUtilities.convertRectangle(add.parent, add.bounds, root)
            val heading = SwingUtilities.convertRectangle(title.parent, title.bounds, root)
            check(title.isVisible && title.font.isBold && title.font.size2D >= tabs.first().font.size2D + 2)
            check(heading.y - actions.maxY >= 10 && heading.width >= title.getFontMetrics(title.font).stringWidth(title.text)) {
                "Crowded heading at $w: $heading below $actions"
            }
            for (tab in tabs) {
                val box = SwingUtilities.convertRectangle(tab.parent, tab.bounds, root)
                check(box.maxX < actions.x && actions.width > 0)
                check(tab.parent.height == actions.height && kotlin.math.abs(box.centerY - actions.centerY) <= 1)
                check(box.y < 40 && box.width >= tab.getFontMetrics(tab.font).stringWidth(tab.text) + tab.insets.left + tab.insets.right)
            }
            val modelRect = SwingUtilities.convertRectangle(model.parent,model.bounds,root)
            val depthRect = SwingUtilities.convertRectangle(depth.parent,depth.bounds,root)
            check(depthRect.y == modelRect.y && depthRect.height == modelRect.height &&
                modelRect.maxX <= depthRect.x && depthRect.maxX <= pos.x) { "Overlapping selectors $modelRect $depthRect $pos" }
            check(model.width >= 150 && model.itemCount == 3) { "Model selector width " + model.width + ", count " + model.itemCount }
            for (pane in all(panel).filterIsInstance<JTextPane>()) {
                val end = pane.modelToView2D(pane.document.length)
                check(end == null || end.maxY <= pane.height + 2) { "Truncated ${pane.text.take(28)} at $w, ${pane.height} vs ${end?.maxY}" }
                if (pane.text == "requires_grad=False") {
                    check(end.x <= pane.width - pane.insets.right + 1) { "Clipped identifier at $w: $end in ${pane.bounds}" }
                }
            }
            report.appendText("PASS $prefix ${theme.name} sidebar ${w}px, author ${author.font.size}pt, composer ${input.font.size}pt\n")
        }
    }
    laf.setCurrentLookAndFeel(initial,false)
    laf.updateUI()
    if (prefix == "answer") {
        val window = JWindow().apply {
            focusableWindowState = false
            contentPane.add(panel)
            setSize(480, 760)
            isVisible = true
        }
        try {
            delay(150)
            window.validate()
            crossBlockSelection(panel, report)
        } finally {
            window.contentPane.remove(panel)
            root.contentPane.add(panel)
            window.dispose()
        }
        selectionCheck(all(panel).filterIsInstance<JTextPane>().single { "NumPy 数组" in it.text }, report)
    }
    root.contentPane.remove(panel)
    if (prefix == "answer") return
    val enter = KeyStroke.getKeyStroke("ENTER")
    val shift = KeyStroke.getKeyStroke("shift ENTER")
    check(input.inputMap.get(enter) == "send" && input.inputMap.get(shift) == "newline")
    val text = input.text
    val composition = InputMethodEvent(input,InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,AttributedString("拼音").iterator,0,null,null)
    input.inputMethodListeners.forEach { it.inputMethodTextChanged(composition) }
    input.actionMap.get("send").actionPerformed(null)
    check(input.text == text && panel.proposal?.count == 4)
    report.appendText("PASS Enter, Shift+Enter bindings and simulated IME composition guard\n")
}

suspend fun promptChecks(panel: ChatPanel, report: File, prefix: String, action: String) {
    if (GraphicsEnvironment.isHeadless()) return
    val laf = LafManager.getInstance()
    val prior = laf.currentUIThemeLookAndFeel
    val root = JRootPane().apply { contentPane.add(panel) }
    try {
        for (theme in listOf(checkNotNull(laf.defaultLightLaf), checkNotNull(laf.defaultDarkLaf))) {
            laf.setCurrentLookAndFeel(theme, false)
            laf.updateUI()
            SwingUtilities.updateComponentTreeUI(root)
            delay(80)
            for (width in listOf(320, 400, 480)) {
                root.setSize(width, 760)
                repeat(5) { layoutTree(root) }
                val shot = BufferedImage(width, 760, BufferedImage.TYPE_INT_RGB)
                val g = shot.createGraphics()
                try { root.printAll(g) } finally { g.dispose() }
                val name = "$prefix-${if (theme.isDark) "dark" else "light"}-$width"
                ImageIO.write(shot, "png", File(report.parentFile, "$name.png"))
                if (prefix == "active-queue") {
                    val controls = all(panel).filterIsInstance<JButton>()
                    for (label in listOf("补充本轮", "排队", "取回", "停止")) {
                        val control = controls.single { it.accessibleContext.accessibleName == label }
                        check(control.isVisible && control.isEnabled && control.width >= control.preferredSize.width) {
                            "$name $label ${control.bounds} ${control.preferredSize}"
                        }
                    }
                    val counter = all(panel).filterIsInstance<JLabel>().single {
                        it.accessibleContext.accessibleName == "进行中的请求和费用"
                    }
                    check(counter.width >= counter.preferredSize.width && "待回执" in counter.text) {
                        "$name ${counter.text} ${counter.bounds} ${counter.preferredSize}"
                    }
                    fun authorY(label: String) = all(panel).filterIsInstance<JLabel>().single { it.text == label }
                        .let { SwingUtilities.convertPoint(it, 0, 0, panel).y }
                    check(authorY("你") < authorY("CodeTwill")) { "Revised user request below the answer" }
                }
                for (button in all(panel).filterIsInstance<JButton>().filter {
                    it.text == action || it.accessibleContext.accessibleName == "停止"
                }) {
                    val box = SwingUtilities.convertRectangle(button.parent, button.bounds, panel)
                    check(box.height > 12 && box.width > 16 && box.x >= 0 && box.maxX <= width && box.minY >= 0 && box.maxY < 760) {
                        "$name ${button.text} clipped $box"
                    }
                }
            }
        }
        report.appendText("PASS $prefix actions and stop visible at 320/400/480 px under both themes\n")
    } finally {
        root.contentPane.remove(panel)
        if (prior != null) {
            laf.setCurrentLookAndFeel(prior, false)
            laf.updateUI()
        }
    }
}

private fun metricDetails(report: File, theme: String) {
    val longId = "example-lab/kotlin-large-lightning-extended-1.2-instruct-2026-12-01:balanced"
    val details = TaskMetrics("proposed", Effort.DEFAULT, 0, 4900, 560, 1, 0, 0, 1800, 234, null,
        listOf(RoundTrace(480, 3600, 80, Usage(1800, 234, 850), true, model = longId, kind = RequestKind.INITIAL,
            repairs = mapOf(LocalRepair.IDENTIFIER to 1))), routed = true,
        routeReason = "重构 · 高风险 · 无可比样本，按能力选择 · 价格未知 · $longId · 备选效果未验证",
        checks = listOf(CheckTrace(RunSite.COPY, CheckKind.GRADLE, CheckState.PASSED, 12, 210, 290, 0, 4400)),
        planWaitMs = 400, prepareMs = 80, parseMs = 7, renderMs = 32).panel(longId, true)
    val root = JRootPane()
    root.contentPane.add(details)
    root.setSize(root.preferredSize)
    repeat(4) { layoutTree(root) }
    val labels = all(details).filterIsInstance<JLabel>().mapNotNull { it.text }
    check(all(details).filterIsInstance<JLabel>().any { it.toolTipText == longId })
    check("预估费用" !in labels)
    for (part in listOf("费用未知", "准备 80 ms", "排版 32 ms", "临时副本", "测试通过", "12 项测试", "本地修正 1 处"))
        check(labels.any { part in it }) { part }
    val image = BufferedImage(root.width, root.height, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try { root.paint(g) } finally { g.dispose() }
    ImageIO.write(image, "png", File(report.parentFile, "metrics-$theme.png"))
    check(root.width <= com.intellij.util.ui.JBUI.scale(560)) { "Unbounded model ID: ${root.size}" }
    report.appendText("PASS $theme usage details include verification, local repairs, unknown cost and timing\n")
}
