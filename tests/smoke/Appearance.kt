package sandbox

import com.intellij.ide.ui.LafManager
import com.intellij.ui.components.JBTextArea
import dev.luke.assistant.ChatPanel
import dev.luke.assistant.Effort
import dev.luke.assistant.EffortPicker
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

fun verifySetup(report: File) {
    val panel = com.intellij.ui.components.JBScrollPane(
        dev.luke.assistant.QuickSetup(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)) {}
    ).apply {
        border = com.intellij.util.ui.JBUI.Borders.empty(3, 9, 8, 9)
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }
    val root = JRootPane()
    root.contentPane.add(panel)
    fun layout(node: Container) {
        node.doLayout()
        node.components.filterIsInstance<Container>().forEach(::layout)
    }
    for (width in listOf(320, 400, 480)) {
        root.setSize(width, 720)
        repeat(4) { layout(root) }
        val controls = all(panel)
        val key = controls.filterIsInstance<JPasswordField>().single()
        val address = controls.filterIsInstance<JTextField>().single { it.text == "https://api.deepseek.com" }
        val confirm = controls.filterIsInstance<JButton>().single { it.text == "同意并启用 CodeTwill" }
        val provider = controls.filterIsInstance<JComboBox<*>>().first()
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
    selector.selectedIndex = 1
    check(dev.luke.assistant.settings().chat.model == "another" && dev.luke.assistant.settings().fill == current.fill)
    kotlinx.coroutines.withTimeout(2000) { while (depth.isEnabled) delay(30) }
    selector.selectedIndex = 0
    kotlinx.coroutines.withTimeout(2000) { while (!depth.isEnabled) delay(30) }
    check(depth.selectedItem == current.target(true).effort)
    report.appendText("PASS reasoning selector disabled on unknown model and restored on return\n")
    report.appendText("PASS model list loaded and switched without changing completion model\n")
    val root = JRootPane()
    root.contentPane.add(panel)
    input.text = "请继续检查这个跨模块需求，补充错误处理和覆盖边界条件的单元测试。"
    fun layout(node: Container) {
        node.doLayout()
        node.components.filterIsInstance<Container>().forEach(::layout)
    }
    for (theme in listOf(checkNotNull(laf.defaultLightLaf), checkNotNull(laf.defaultDarkLaf))) {
        laf.setCurrentLookAndFeel(theme,false)
        laf.updateUI()
        SwingUtilities.updateComponentTreeUI(root)
        delay(150)
        for (w in listOf(320,400,480)) {
            root.setSize(w,760)
            repeat(4) { layout(root) }
            all(panel).filterIsInstance<JScrollPane>().maxByOrNull { it.height }?.verticalScrollBar?.let { it.value = it.maximum }
            layout(root)
            val image = BufferedImage(w,760,BufferedImage.TYPE_INT_RGB)
            val graphics = image.createGraphics()
            try { root.printAll(graphics) } finally { graphics.dispose() }
            val name = prefix + "-" + (if (theme.isDark) "dark" else "light") + "-$w"
            ImageIO.write(image,"png",File(report.parentFile,"$name.png"))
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
            }
            report.appendText("PASS " + prefix + " " + theme.name + " sidebar " + w + "px\n")
        }
    }
    laf.setCurrentLookAndFeel(initial,false)
    laf.updateUI()
    if (prefix == "answer") selectionCheck(all(panel).filterIsInstance<JTextPane>().single { "NumPy 数组" in it.text }, report)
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
