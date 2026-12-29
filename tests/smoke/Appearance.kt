package sandbox

import com.intellij.ide.ui.LafManager
import com.intellij.ui.components.JBTextArea
import dev.luke.assistant.ChatPanel
import dev.luke.assistant.Backend
import dev.luke.assistant.Config
import dev.luke.assistant.Profile
import dev.luke.assistant.Settings
import dev.luke.assistant.SettingsPage
import com.intellij.openapi.components.service
import dev.luke.assistant.Effort
import dev.luke.assistant.EffortPicker
import dev.luke.assistant.ModelInfo
import dev.luke.assistant.ModelPicker
import kotlinx.coroutines.delay
import java.awt.*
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

private fun crossBlockSelection(panel: ChatPanel, report: File) {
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
    check(heading.caret.isSelectionVisible && heading.selectedText == expected) { "Forward drag: ${heading.selectedText}" }
    check(cell.caret.isSelectionVisible && cell.selectedText == cell.text)
    val image = BufferedImage(panel.width, panel.height, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try { panel.printAll(g) } finally { g.dispose() }
    ImageIO.write(image, "png", File(report.parentFile, "selection.png"))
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

private fun layoutTree(node: Container) {
    node.doLayout()
    node.components.filterIsInstance<Container>().forEach(::layoutTree)
}

fun verifyServices(page: SettingsPage, form: JComponent, report: File) {
    val config = Config(chat = Profile(Backend.COMPATIBLE, Backend.COMPATIBLE.base, "gpt-5.4"),
        fill = Profile(Backend.COMPATIBLE, "https://example.org/v1", "custom-model"))
    service<Settings>().loadState(config)
    page.reset()
    check(!page.isModified)
    val controls = all(form)
    val services = controls.filterIsInstance<JComboBox<*>>().filter { it.getItemAt(0).toString() == "DeepSeek" }
    check(services.map { it.selectedItem.toString() } == listOf("OpenAI", "自定义"))
    val fields = controls.filterIsInstance<JTextField>().filter { it.text.startsWith("https://") }
    check(fields.map { it.text } == listOf(config.chat.address, config.fill.address))
    check(!fields[0].isEditable && fields[1].isEditable)
    val root = JRootPane()
    root.contentPane.add(form)
    for (width in listOf(480, 720)) {
        root.setSize(width, 850)
        repeat(4) { layoutTree(root) }
        for ((picker, address) in services.zip(fields)) {
            val box = SwingUtilities.convertRectangle(picker.parent, picker.bounds, root)
            val base = SwingUtilities.convertRectangle(address.parent, address.bounds, root)
            check(box.x == base.x && box.width == base.width && box.width >= 150 && box.maxX <= width) { "Service $box address $base" }
        }
        val image = BufferedImage(width, 850, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try { root.printAll(g) } finally { g.dispose() }
        ImageIO.write(image, "png", File(report.parentFile, "services-$width.png"))
    }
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
            check(picker.id.isEmpty() && selector.itemCount == 2 && selector.selectedIndex == -1)
            check((0..1).map { selector.getItemAt(it) } == allowed)
            picker.setChoices(allowed, "account/two", preserve = true, accountOnly = true)
            check(picker.id == "account/two")
            picker.setChoices(emptyList(), "account/two", preserve = true, accountOnly = true)
            check(picker.id.isEmpty() && selector.itemCount == 0)
            report.appendText("PASS OpenRouter catalog hides unavailable preferences without silently switching models\n")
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
        val address = controls.filterIsInstance<JTextField>().single { it.text == "https://api.deepseek.com" }
        val confirm = controls.filterIsInstance<JButton>().single { it.text == "同意并启用 CodeTwill" }
        val provider = controls.filterIsInstance<JComboBox<*>>().first()
        provider.selectedIndex = 1
        check(provider.selectedItem.toString() == "OpenAI" && address.text == Backend.COMPATIBLE.base && !address.isEditable)
        for (backend in listOf(Backend.BAILIAN, Backend.OPENROUTER)) {
            provider.selectedIndex = (0 until provider.itemCount).first { provider.getItemAt(it).toString() == backend.label }
            check(address.text == backend.base && !confirm.isEnabled)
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
    val input = all(panel).filterIsInstance<JBTextArea>().first()
    val selector = all(panel).filterIsInstance<JComboBox<*>>().first { it.accessibleContext.accessibleName == "对话模型" }
    kotlinx.coroutines.withTimeout(5000) { while (selector.itemCount != 2) delay(60) }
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
    selector.selectedIndex = 1
    val updated = dev.luke.assistant.settings()
    check(updated.forMode(editing).model == "another" && updated.fill == current.fill)
    if (editing) check(updated.target(true) == current.target(true))
    kotlinx.coroutines.withTimeout(2000) { while (depth.isEnabled) delay(30) }
    selector.selectedIndex = 0
    kotlinx.coroutines.withTimeout(2000) { while (!depth.isEnabled) delay(30) }
    check(depth.selectedItem == current.forMode(editing).effort)
    report.appendText("PASS reasoning selector disabled on unknown model and restored on return\n")
    report.appendText("PASS model list loaded and switched without changing completion model\n")
    val root = JRootPane()
    root.contentPane.add(panel)
    input.text = "请继续检查这个跨模块需求，补充错误处理和覆盖边界条件的单元测试。"
    for (theme in listOf(checkNotNull(laf.defaultLightLaf), checkNotNull(laf.defaultDarkLaf))) {
        laf.setCurrentLookAndFeel(theme,false)
        laf.updateUI()
        SwingUtilities.updateComponentTreeUI(root)
        delay(150)
        for (w in listOf(320,400,480)) {
            root.setSize(w,760)
            repeat(4) { layoutTree(root) }
            all(panel).filterIsInstance<JScrollPane>().maxByOrNull { it.height }?.verticalScrollBar?.let { it.value = it.maximum }
            layoutTree(root)
            val image = BufferedImage(w,760,BufferedImage.TYPE_INT_RGB)
            val graphics = image.createGraphics()
            try { root.printAll(graphics) } finally { graphics.dispose() }
            val name = prefix + "-" + (if (theme.isDark) "dark" else "light") + "-$w"
            ImageIO.write(image,"png",File(report.parentFile,"$name.png"))
            val metrics = all(panel).filterIsInstance<JButton>().last { it.accessibleContext.accessibleName == "任务用量与耗时" }
            val action = SwingUtilities.convertRectangle(metrics.parent, metrics.bounds, root)
            check(action.x >= 0 && action.maxX <= w && action.height > 0) { "Clipped metrics at $w: $action" }
            val send = all(panel).filterIsInstance<JButton>().first { it.accessibleContext.accessibleName == "发送" }
            val pos = SwingUtilities.convertRectangle(send.parent,send.bounds,root)
            check(pos.x >= 0 && pos.x + pos.width <= w && pos.y + pos.height <= 760 && pos.height > 0)
            val model = all(panel).filterIsInstance<JComboBox<*>>().first { it.accessibleContext.accessibleName == "对话模型" }
            val tabs = all(panel).filterIsInstance<JToggleButton>().filter { it.text == "问答" || it.text == "编辑" }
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
            check(model.width >= 150 && model.itemCount == 2) { "Model selector width " + model.width + ", count " + model.itemCount }
            for (pane in all(panel).filterIsInstance<JTextPane>()) {
                val end = pane.modelToView2D(pane.document.length)
                check(end == null || end.maxY <= pane.height + 2) { "Truncated ${pane.text.take(28)} at $w, ${pane.height} vs ${end?.maxY}" }
                if (pane.text == "requires_grad=False") {
                    check(end.x <= pane.width - pane.insets.right + 1) { "Clipped identifier at $w: $end in ${pane.bounds}" }
                }
            }
            report.appendText("PASS " + prefix + " " + theme.name + " sidebar " + w + "px\n")
        }
    }
    laf.setCurrentLookAndFeel(initial,false)
    laf.updateUI()
    if (prefix == "answer") {
        crossBlockSelection(panel, report)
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
