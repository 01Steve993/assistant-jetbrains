package dev.luke.assistant

import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.openapi.util.IconLoader
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.*
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.*
import javax.swing.text.*

internal fun iconButton(label: String, image: Icon, action: () -> Unit): JButton = object : JButton(image) {
    override fun paintComponent(g: Graphics) {
        if (model.isRollover || hasFocus()) {
            g.color = if (hasFocus()) tint else inlineTint
            val arc = JBUI.scale(10)
            g.fillRoundRect(0, 0, width, height, arc, arc)
        }
        super.paintComponent(g)
    }
}.apply {
    isRolloverEnabled = true
    toolTipText = label
    accessibleContext.accessibleName = label
    isContentAreaFilled = false
    border = JBUI.Borders.empty(4)
    preferredSize = JBUI.size(26, 26)
    minimumSize = preferredSize
    addActionListener { action() }
}

internal fun strip(vararg children: Component) = JPanel(FlowLayout(FlowLayout.LEADING, JBUI.scale(3), 0)).apply {
    isOpaque = false
    children.forEach { add(it) }
}

internal class ModeTabs(private val change: (Boolean) -> Unit) : JPanel(GridLayout(1, 2)) {
    private val group = ButtonGroup()
    private fun tab(label: String, edit: Boolean) = object : JToggleButton(label) {
        override fun getPreferredSize(): Dimension {
            val metrics = getFontMetrics(font)
            return Dimension(metrics.stringWidth(text) + JBUI.scale(20), JBUI.scale(22))
        }
    }.apply {
        isOpaque = false
        isContentAreaFilled = false
        border = JBUI.Borders.empty(0, 8)
        group.add(this)
        addActionListener { change(edit) }
    }
    private val ask = tab("问答", false)
    private val edit = tab("编辑", true)
    private var position = 0f
    private val slide = Timer(15) { event ->
        position = (position + if (edit.isSelected) 0.2f else -0.2f).coerceIn(0f, 1f)
        if (position == 0f || position == 1f) (event.source as Timer).stop()
        repaint()
    }

    init {
        isOpaque = false
        border = JBUI.Borders.empty(2)
        getAccessibleContext().accessibleName = "工作模式"
        add(ask)
        add(edit)
        ask.isSelected = true
        edit.addItemListener {
            if (isShowing) slide.start() else position = if (edit.isSelected) 1f else 0f
        }
    }

    fun select(editing: Boolean) { (if (editing) edit else ask).isSelected = true }

    override fun paintComponent(g: Graphics) {
        val canvas = g.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(10)
            canvas.color = inlineTint
            canvas.fillRoundRect(0, 0, width, height, arc, arc)
            val x = ask.x + ((edit.x - ask.x) * position).toInt()
            canvas.color = UIUtil.getTextFieldBackground()
            canvas.fillRoundRect(x, ask.y, ask.width, ask.height, arc, arc)
            canvas.color = if (ask.hasFocus() || edit.hasFocus()) JBUI.CurrentTheme.Link.Foreground.ENABLED else UIUtil.getBoundsColor()
            canvas.drawRoundRect(x, ask.y, ask.width - 1, ask.height - 1, arc, arc)
        } finally { canvas.dispose() }
    }
}

internal class Stack : JPanel(VerticalLayout(0)), Scrollable {
    init { isOpaque = false }
    override fun getPreferredScrollableViewportSize() = preferredSize
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
    override fun getScrollableUnitIncrement(rect: Rectangle, orientation: Int, dir: Int) = JBUI.scale(19)
    override fun getScrollableBlockIncrement(rect: Rectangle, orientation: Int, dir: Int) = rect.height
    fun row(item: JComponent, top: Int = 0): JPanel {
        val row = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.emptyTop(top)
            add(item)
        }
        add(row)
        return row
    }
}

internal class TranscriptScroll(timeline: Stack) : JBScrollPane(timeline) {
    var following = false
        private set
    private var scheduled = false

    init {
        border = JBUI.Borders.empty()
        isOpaque = false
        viewport.isOpaque = false
        horizontalScrollBarPolicy = HORIZONTAL_SCROLLBAR_NEVER
        val range = verticalScrollBar.model
        var end = range.maximum - range.extent
        var position = range.value
        range.addChangeListener {
            val next = range.maximum - range.extent
            // Swing can clamp the position first and report a smaller range in a second event.
            // Reaching that end also counts as following, even when the position did not move.
            if (range.value == next && next > 0) following = true
            else if (next == end && position != range.value) following = false
            position = range.value
            end = next
            if (following && position < end && !range.valueIsAdjusting) scrollToEnd()
        }
    }

    fun followAnswer() {
        following = true
        scrollToEnd()
    }

    fun stopFollowing() { following = false }

    private fun scrollToEnd() {
        if (scheduled) return
        scheduled = true
        SwingUtilities.invokeLater {
            scheduled = false
            val range = verticalScrollBar.model
            if (following && !range.valueIsAdjusting) range.value = range.maximum - range.extent
        }
    }
}

internal fun copyText(text: String) = CopyPasteManager.getInstance().setContents(StringSelection(text))

private class MessageCaret : DefaultCaret() {
    // Swing clamps hits on a wrapped row to its last character, even past its right edge.
    // The same offset has two positions: the end of this row and the start of the next.
    private fun wrappedEnd(e: MouseEvent): Int? {
        val pane = component
        val index = pane.viewToModel2D(e.point)
        if (index !in 0 until pane.document.length) return null
        val start = pane.modelToView2D(index) ?: return null
        val next = pane.modelToView2D(index + 1) ?: return null
        if (next.y <= start.centerY || pane.document.getText(index, 1) == "\n") return null
        val edge = pane.ui.modelToView2D(pane, index + 1, Position.Bias.Backward) ?: return null
        return (index + 1).takeIf { edge.x > start.x && e.x >= (start.x + edge.x) / 2 }
    }

    override fun positionCaret(e: MouseEvent) {
        val end = wrappedEnd(e) ?: return super.positionCaret(e)
        setDot(end, Position.Bias.Backward)
    }

    override fun moveCaret(e: MouseEvent) {
        val end = wrappedEnd(e) ?: return super.moveCaret(e)
        moveDot(end, Position.Bias.Backward)
    }
}

internal fun messagePane() = object : JTextPane() {
    override fun getScrollableTracksViewportWidth() = true
    override fun getMinimumSize() = Dimension(1, preferredSize.height)
    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        val resized = width != this.width
        super.setBounds(x, y, width, height)
        if (resized) revalidate()
    }
}.apply {
    isOpaque = false
    isEditable = false
    font = UIUtil.getLabelFont()
    border = JBUI.Borders.empty()
    caret = MessageCaret().apply { updatePolicy = DefaultCaret.NEVER_UPDATE }
}


internal val tint = JBColor(0xE7F0FE, 0x253451)
private val inlineTint = JBColor(0xE9EBF0, 0x32353C)
private val muted = JBColor(0x565D6B, 0xACB1BE)

internal class RoundedPanel(private val radius: Int, private val fill: () -> Color) : JPanel(BorderLayout()) {
    var stroke: Color? = null
    init { isOpaque = false }
    override fun paintComponent(g: Graphics) {
        val canvas = g.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(radius * 2)
            canvas.color = fill()
            canvas.fillRoundRect(0, 0, width, height, arc, arc)
            stroke?.let {
                canvas.color = it
                canvas.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
            }
        } finally { canvas.dispose() }
    }
}

private fun JTextPane.spaceLines(factor: Float) {
    val style = SimpleAttributeSet()
    StyleConstants.setLineSpacing(style, factor)
    styledDocument.setParagraphAttributes(0, document.length, style, false)
}

internal fun Stack.question(prompt: String, edit: Boolean) {
    val bubble = RoundedPanel(12) { tint }.apply {
        border = JBUI.Borders.empty(8, 12, 9, 12)
        add(JLabel(if (edit) "你 · 编辑" else "你").apply {
            font = JBFont.small().asBold()
            foreground = JBColor(0x285CAC, 0xA9C9FF)
            border = JBUI.Borders.emptyBottom(4)
        }, BorderLayout.NORTH)
        add(messagePane().apply { text = prompt; spaceLines(0.22f) })
    }
    val metrics = bubble.getFontMetrics(UIUtil.getLabelFont())
    val preferred = prompt.lineSequence().maxOf { metrics.stringWidth(it) } + JBUI.scale(30)
    row(object : JPanel(BorderLayout()) {
        override fun getInsets(): Insets = Insets(0, maxOf(JBUI.scale(26), width - maxOf(preferred, JBUI.scale(88))), 0, 0)
    }.apply {
        isOpaque = false
        add(bubble)
    }, if (componentCount == 0) 6 else 21)
}

internal fun Stack.assistant(model: String, complete: Boolean = true): JLabel {
    val detail = JLabel(" " + model + if (complete) "" else " · 未完成")
    row(JPanel(BorderLayout(8, 0)).apply {
        isOpaque = false
        add(JLabel("CodeTwill", IconLoader.getIcon("/icons/assistant.svg", ChatPanel::class.java), SwingConstants.LEFT).apply {
            font = font.deriveFont(Font.BOLD)
            iconTextGap = JBUI.scale(6)
        }, BorderLayout.WEST)
        add(detail.apply {
            foreground = muted
            font = JBFont.small()
            toolTipText = text
        })
    }, 17)
    return detail
}

internal class ReplyView(private val project: Project, private var files: List<String>, private val jump: (String, Int) -> Unit) {
    val panel = Stack()
    private var previous = emptyList<ReplyBlock>()

    private var lastCode: CodeView? = null
    private var lastText: JTextPane? = null

    fun show(blocks: List<ReplyBlock>, sources: List<String> = files) {
        files = sources
        var common = 0
        while (common < minOf(previous.size, blocks.size) && previous[common] == blocks[common]) common++
        if (common == blocks.size && common == previous.size) return
        if (common == blocks.size && common > 0) common--
        if (common == previous.lastIndex && common < blocks.size) {
            val old = previous[common]
            val next = blocks[common]
            if (old is ReplyBlock.Code && next is ReplyBlock.Code && old.language == next.language) {
                checkNotNull(lastCode).update(next.text)
                common++
            } else if (old is ReplyBlock.Prose && next is ReplyBlock.Prose && old.copy(spans = next.spans) == next) {
                writeText(checkNotNull(lastText), next, old.spans)
                common++
            }
        }
        while (panel.componentCount > common) panel.remove(panel.componentCount - 1)
        for (i in common until blocks.size) {
            val b = blocks[i]
            when (b) {
                ReplyBlock.Divider -> panel.row(JSeparator(), 14)
                is ReplyBlock.Code -> {
                    val view = CodeView(project, b)
                    lastCode = view
                    panel.row(view.panel, 10)
                }
                is ReplyBlock.TableRow -> panel.row(tableRow(b), if (b.header) 10 else 0)
                is ReplyBlock.Prose -> {
                    val gap = when {
                        i == 0 -> 9
                        b.heading > 0 -> if (blocks[i-1] == ReplyBlock.Divider) 11 else 18
                        b.depth > 0 -> 6
                        else -> 10
                    }
                    val pane = messagePane()
                    lastText = pane
                    panel.row(prose(b, pane), gap)
                }
            }
        }
        if (blocks.lastOrNull() !is ReplyBlock.Code) lastCode = null
        if (blocks.lastOrNull() !is ReplyBlock.Prose) lastText = null
        previous = blocks
        panel.revalidate()
        panel.repaint()
    }

    private fun tableRow(row: ReplyBlock.TableRow) = JPanel(GridLayout(1, 0)).apply {
        isOpaque = row.header
        background = inlineTint
        val rule = JBColor(0xDADFE6, 0x41454D)
        border = JBUI.Borders.customLine(rule, if (row.header) 1 else 0, 1, 1, 1)
        row.cells.forEachIndexed { i, spans ->
            add(prose(ReplyBlock.Prose(spans, 0, false, "", 0)).apply {
                border = JBUI.Borders.compound(JBUI.Borders.customLine(rule, 0, if (i == 0) 0 else 1, 0, 0),
                    JBUI.Borders.empty(5, 8))
            })
        }
    }

    private fun writeText(pane: JTextPane, b: ReplyBlock.Prose, old: List<Span> = emptyList()) {
        val doc = pane.styledDocument
        val scheme = EditorColorsManager.getInstance().globalScheme
        val size = pane.font.size + when (b.heading) { 1 -> 4; 2 -> 2; else -> 0 }
        fun source(start: Int, length: Int, target: String) {
            if (target.substringBeforeLast(':', target) !in files) return
            val attr = SimpleAttributeSet()
            attr.addAttribute("source", target)
            StyleConstants.setForeground(attr, JBUI.CurrentTheme.Link.Foreground.ENABLED)
            StyleConstants.setUnderline(attr, true)
            doc.setCharacterAttributes(start, length, attr, false)
        }
        var shared = 0
        var offset = 0
        while (shared < minOf(old.size, b.spans.size) && old[shared] == b.spans[shared]) {
            offset += old[shared++].text.length
        }
        if (doc.length > offset) doc.remove(offset, doc.length - offset)
        for (i in shared until b.spans.size) {
            val span = b.spans[i]
            val style = SimpleAttributeSet()
            StyleConstants.setBold(style, span.bold)
            StyleConstants.setItalic(style, span.italic)
            StyleConstants.setFontSize(style, size)
            if (span.code) {
                StyleConstants.setFontFamily(style, scheme.editorFontName)
                StyleConstants.setBackground(style, inlineTint)
            }
            val start = doc.length
            doc.insertString(start, span.text, style)
            if (span.link != null || span.code) source(start, span.text.length, span.link ?: span.text)
        }
        pane.spaceLines(if (b.heading > 0) 0.12f else 0.25f)
        if (files.isNotEmpty()) {
            for (match in pathLine.findAll(pane.text)) source(match.range.first, match.value.length, match.value)
        }
    }

    private fun prose(b: ReplyBlock.Prose, pane: JTextPane = messagePane()): JComponent {
        writeText(pane, b)
        if (files.isNotEmpty()) {
            val doc = pane.styledDocument
            val listener = object : MouseAdapter() {
                fun link(e: MouseEvent) = doc.getCharacterElement(pane.viewToModel2D(e.point)).attributes.getAttribute("source") as? String
                override fun mouseMoved(e: MouseEvent) {
                    pane.cursor = Cursor.getPredefinedCursor(if (link(e) == null) Cursor.TEXT_CURSOR else Cursor.HAND_CURSOR)
                }
                override fun mouseClicked(e: MouseEvent) {
                    val name = link(e) ?: return
                    jump(name.substringBeforeLast(':',name), name.substringAfterLast(':').toIntOrNull() ?: 1)
                }
            }
            pane.addMouseListener(listener)
            pane.addMouseMotionListener(listener)
        }
        if (b.depth == 0 && !b.quote) return pane
        return JPanel(BorderLayout(7,0)).apply {
            isOpaque = false
            if (b.depth > 0) {
                border = JBUI.Borders.emptyLeft(14 * (b.depth - 1))
                add(JLabel(b.marker).apply {
                    verticalAlignment = SwingConstants.TOP
                    horizontalAlignment = SwingConstants.RIGHT
                    foreground = JBUI.CurrentTheme.Link.Foreground.ENABLED
                    preferredSize = JBUI.size(if (b.marker.length <= 1) 12 else 24, 18)
                }, BorderLayout.WEST)
            }
            if (b.quote) {
                pane.foreground = muted
                border = JBUI.Borders.compound(
                    JBUI.Borders.customLine(JBUI.CurrentTheme.Link.Foreground.ENABLED,0,2,0,0),
                    JBUI.Borders.empty(1,10,1,2))
            }
            add(pane)
        }
    }

    companion object {
        private val pathLine = Regex("""[\p{L}\w./-]+\.\w+:\d+""")
    }
}

private class CodeView(private val project: Project, block: ReplyBlock.Code) {
    private val language = block.language
    private val ext = when (val name = language.lowercase()) {
        "python", "python3" -> "py"
        "kotlin" -> "kt"
        "javascript" -> "js"
        "typescript" -> "ts"
        "shell", "bash" -> "sh"
        else -> name
    }
    private val pane = messagePane()
    private var code = ""

    fun update(text: String) {
        val doc = pane.styledDocument
        if (text.startsWith(code)) doc.insertString(doc.length, text.substring(code.length), null)
        else pane.text = text
        code = text
        highlight()
    }

    private fun highlight() {
        val scheme = EditorColorsManager.getInstance().globalScheme
        pane.font = Font(scheme.editorFontName, Font.PLAIN, scheme.editorFontSize)
        pane.foreground = scheme.defaultForeground
        pane.spaceLines(0.16f)
        val type = FileTypeManager.getInstance().getFileTypeByExtension(ext)
        val highlighter = SyntaxHighlighterFactory.getSyntaxHighlighter(type, project, null) ?: return
        val lexer = highlighter.highlightingLexer
        lexer.start(code)
        while (lexer.tokenType != null) {
            var color: Color? = null
            for (key in highlighter.getTokenHighlights(lexer.tokenType)) {
                color = scheme.getAttributes(key)?.foregroundColor ?: color
            }
            val doc = pane.styledDocument
            val element = doc.getCharacterElement(lexer.tokenStart)
            if (element.endOffset < lexer.tokenEnd || element.attributes.getAttribute(StyleConstants.Foreground) != color) {
                val attr = SimpleAttributeSet()
                if (color != null) StyleConstants.setForeground(attr, color)
                doc.setCharacterAttributes(lexer.tokenStart, lexer.tokenEnd - lexer.tokenStart, attr, true)
            }
            lexer.advance()
        }
    }
    init {
        update(block.text)
        pane.addPropertyChangeListener("UI") { highlight() }
    }

    val panel = RoundedPanel(10) { EditorColorsManager.getInstance().globalScheme.defaultBackground }.apply {
        stroke = JBColor(0xDADFE6, 0x41454D)
        border = JBUI.Borders.empty(1,1,1,1)
        val bar = RoundedPanel(9) { JBColor(0xEDF0F5, 0x2B2E34) }.apply {
            border = JBUI.Borders.empty(2, 10, 2, 4)
            add(JLabel(" " + language.ifEmpty { "代码" }).apply { font = JBFont.small().asBold() })
            add(iconButton("复制代码", AllIcons.Actions.Copy) { copyText(code) }, BorderLayout.EAST)
        }
        add(bar, BorderLayout.NORTH)
        add(object : JBScrollPane(pane) {
            override fun getPreferredSize() = Dimension(1, minOf(JBUI.scale(310), pane.preferredSize.height + JBUI.scale(19)))
        }.apply {
            border = JBUI.Borders.empty(8, 11, 10, 11)
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            isOpaque = false
            viewport.isOpaque = false
        })
    }
}
