package sandbox

import com.intellij.ide.ui.LafManager
import com.intellij.ui.components.JBTextArea
import dev.luke.assistant.ChatPanel
import kotlinx.coroutines.delay
import java.awt.*
import java.awt.image.BufferedImage
import java.io.File
import java.awt.event.InputMethodEvent
import java.text.AttributedString
import javax.imageio.ImageIO
import javax.swing.*

private fun all(c: Component): List<Component> =
    listOf(c) + if (c is Container) c.components.flatMap(::all) else emptyList()

suspend fun sidebarChecks(panel: ChatPanel, report: File, prefix: String = "review") {
    val laf = LafManager.getInstance()
    val initial = laf.currentUIThemeLookAndFeel
    val input = all(panel).filterIsInstance<JBTextArea>().first()
    val selector = all(panel).filterIsInstance<JComboBox<*>>().first { it.accessibleContext.accessibleName == "对话模型" }
    kotlinx.coroutines.withTimeout(5000) { while (selector.itemCount != 2) delay(60) }
    val current = dev.luke.assistant.settings()
    selector.selectedIndex = 1
    check(dev.luke.assistant.settings().chat.model == "another" && dev.luke.assistant.settings().fill == current.fill)
    selector.selectedIndex = 0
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
            val send = all(panel).filterIsInstance<JButton>().first { it.text == "发送" }
            val pos = SwingUtilities.convertRectangle(send.parent,send.bounds,root)
            check(pos.x >= 0 && pos.x + pos.width <= w && pos.y + pos.height <= 760 && pos.height > 0)
            val model = all(panel).filterIsInstance<JComboBox<*>>().first { it.accessibleContext.accessibleName == "对话模型" }
            val mode = all(panel).filterIsInstance<JComboBox<*>>().first { it.accessibleContext.accessibleName == "工作模式" }
            val modeRect = SwingUtilities.convertRectangle(mode.parent,mode.bounds,root)
            val modelRect = SwingUtilities.convertRectangle(model.parent,model.bounds,root)
            check(modeRect.y == modelRect.y && modeRect.height == modelRect.height) { "unaligned $modeRect $modelRect" }
            check(model.width >= 85 && model.itemCount == 2) { "Model selector width " + model.width + ", count " + model.itemCount }
            for (pane in all(panel).filterIsInstance<JTextPane>()) {
                val end = pane.modelToView2D(pane.document.length)
                check(end == null || end.maxY <= pane.height + 2) { "Truncated ${pane.text.take(28)} at $w, ${pane.height} vs ${end?.maxY}" }
            }
            report.appendText("PASS " + prefix + " " + theme.name + " sidebar " + w + "px\n")
        }
    }
    laf.setCurrentLookAndFeel(initial,false)
    laf.updateUI()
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
