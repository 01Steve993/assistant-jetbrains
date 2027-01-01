package dev.luke.assistant

import com.intellij.ide.dnd.FileCopyPasteUtil
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Dimension
import java.awt.Graphics
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.IOException
import java.io.StringReader
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.*
import javax.swing.plaf.basic.BasicGraphicsUtils
import javax.swing.text.*
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLEditorKit
import javax.swing.text.html.parser.ParserDelegator
import javax.swing.text.rtf.RTFEditorKit

internal class CodeReference(val path: String, val attachment: Attachment) {
    val label get() = path.substringAfterLast('/') + attachment.suffix
}

internal class Composer(private val project: Project, private val selection: (String, SourceOrigin?) -> CodeReference?,
                        private val attach: (Transferable) -> Unit,
                        jump: (String, Int) -> Unit) : JTextPane() {
    var hint = ""
        set(value) { field = value; repaint() }

    init {
        editorKit = object : MessageEditorKit() {
            // Typing beside a link or formatted run always starts in the normal input style.
            override fun createInputAttributes(element: Element, set: MutableAttributeSet) = set.removeAttributes(set)
        }
        getAccessibleContext().accessibleName = "输入问题或修改需求"
        bindSelectAll()
        navigateSources(jump)
        val original = transferHandler
        transferHandler = object : TransferHandler() {
            override fun getSourceActions(c: JComponent) = original.getSourceActions(c)
            override fun exportToClipboard(c: JComponent, clipboard: Clipboard, action: Int) {
                if (super@Composer.getSelectedText()?.contains('\uFFFC') != true)
                    return original.exportToClipboard(c, clipboard, action)
                clipboard.setContents(StringSelection(selectedText), null)
                if (action == MOVE && isEditable) replaceSelection("")
            }
            private fun attachments(flavors: Array<out DataFlavor>) =
                pictureFlavor(flavors) != null || FileCopyPasteUtil.isFileListFlavorAvailable(flavors)

            override fun canImport(c: JComponent, flavors: Array<out DataFlavor>) =
                DataFlavor.stringFlavor in flavors || attachments(flavors)

            override fun importData(c: JComponent, data: Transferable): Boolean {
                if (!isEnabled || !isEditable) return false
                // Finder and the project tree can also advertise a string containing just the name.
                if (attachments(data.transferDataFlavors)) {
                    attach(data)
                    return true
                }
                val config = settings()
                return pasteText(data, config.pasteWithStyle, config.pasteAsReference)
            }
        }
        componentPopupMenu = JPopupMenu().apply {
            add("剪切").addActionListener { cut() }
            add("复制").addActionListener { copy() }
            add("粘贴").addActionListener { paste() }
            add("粘贴为纯文本").addActionListener { pasteLiteral(false) }
            add("粘贴并保留样式").addActionListener { pasteLiteral(true) }
            addSeparator()
            add("全选").addActionListener { selectAll() }
        }
    }

    override fun updateUI() {
        super.updateUI()
        font = JBFont.label()
        border = JBUI.Borders.empty(7, 8)
        isOpaque = false
    }

    override fun getScrollableTracksViewportWidth() = true
    override fun getMinimumSize() = Dimension(1, preferredSize.height)

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        if (document.length != 0) return
        val fm = g.getFontMetrics(font)
        g.color = UIUtil.getContextHelpForeground()
        g.font = font
        val clipped = BasicGraphicsUtils.getClippedString(this, fm, hint, width - insets.left - insets.right)
        g.drawString(clipped, insets.left, insets.top + fm.ascent)
    }

    override fun paste() {
        CopyPasteManager.getInstance().contents?.let { transferHandler.importData(this, it) }
    }

    private fun pasteLiteral(styled: Boolean) {
        CopyPasteManager.getInstance().contents?.let { pasteText(it, styled, false) }
    }

    private fun pasteText(data: Transferable, styled: Boolean, asReference: Boolean): Boolean {
        if (!isEnabled || !isEditable || !data.isDataFlavorSupported(DataFlavor.stringFlavor)) return false
        val plain = clipboardData { data.getTransferData(DataFlavor.stringFlavor) as? String } ?: return false
        val value = plain.replace("\r\n", "\n").replace('\r', '\n')
        if (value.isEmpty()) return false
        val start = selectionStart
        val source = if (asReference && data.isDataFlavorSupported(SourceOrigin.FLAVOR))
            clipboardData { data.getTransferData(SourceOrigin.FLAVOR) as? SourceOrigin } else null
        val ref = if (asReference) selection(value, source) else null
        val rich = styled && ref == null && source == null && value.length <= 100000
        val answer = if (rich && data.isDataFlavorSupported(markdownFlavor)) answerSpans(value) else emptyList()
        val pasted = when {
            answer.isNotEmpty() -> answer.joinToString("") { it.text }
            rich && '\t' in value -> tableMarkdown(value)
            else -> value
        }
        replaceSelection(ref?.label ?: pasted)
        if (ref != null) {
            val style = sourceStyle("${ref.path}:${ref.attachment.lines!!.first}")
            style.addAttribute(CodeReference::class.java, ref)
            styledDocument.setCharacterAttributes(start, ref.label.length, style, true)
        } else if (styled) {
            if (answer.isNotEmpty()) formatAnswer(start, answer)
            else styledDocument.applyClipboardStyles(start, pasted, data)
            if (rich && '|' in pasted && '-' in pasted) showTables(start, pasted)
        }
        return true
    }

    private fun answerSpans(value: String): List<Span> = buildList {
        val tables = ArrayDeque<String>()
        val blocks = parseReply(value) { from, to, _ -> tables += value.substring(from, to).trimEnd('\n') }
        for (block in blocks) {
            if (block is ReplyBlock.TableRow && !block.header) continue
            if (isNotEmpty()) add(Span(if (block is ReplyBlock.Prose && block.depth > 0) "\n" else "\n\n"))
            when (block) {
                is ReplyBlock.Prose -> {
                    if (block.marker.isNotBlank()) add(Span("  ".repeat(block.depth - 1) + block.marker + " "))
                    addAll(block.spans)
                }
                is ReplyBlock.Code -> add(Span(block.text, code = true))
                is ReplyBlock.TableRow -> add(Span(tables.removeFirst()))
                ReplyBlock.Divider -> add(Span("────────"))
            }
        }
    }

    private fun formatAnswer(start: Int, spans: List<Span>) {
        var offset = start
        for (span in spans) {
            if (span.bold || span.italic || span.code) {
                val style = SimpleAttributeSet()
                if (span.bold) StyleConstants.setBold(style, true)
                if (span.italic) StyleConstants.setItalic(style, true)
                if (span.code) StyleConstants.setBackground(style, inlineTint)
                styledDocument.setCharacterAttributes(offset, span.text.length, style, true)
            }
            offset += span.text.length
        }
    }

    private fun showTables(start: Int, value: String) {
        val view = ReplyView(project, emptyList()) { _, _ -> }
        var delta = 0
        parseReply(value) { from, to, rows ->
            if (rows.isEmpty() || rows.sumOf { it.cells.size } > 400) return@parseReply
            val markdown = value.substring(from, to).trimEnd('\n')
            val grid = TablePreview(markdown, rows.map { view.tableRow(it, compact = true) })
            val offset = start + from + delta
            styledDocument.remove(offset, markdown.length)
            styledDocument.insertString(offset, "\uFFFC", SimpleAttributeSet().apply { StyleConstants.setComponent(this, grid) })
            delta += 1 - markdown.length
        }
    }

    private inner class TablePreview(val markdown: String, rows: List<JPanel>) : JPanel() {
        init {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            getAccessibleContext().accessibleName = "粘贴的表格"
            val edit = object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (e.clickCount != 2 || !isEditable) return
                    val offset = text.indices.firstOrNull {
                        StyleConstants.getComponent(styledDocument.getCharacterElement(it).attributes) === this@TablePreview
                    } ?: return
                    select(offset, offset + 1)
                    replaceSelection(markdown)
                    this@Composer.requestFocusInWindow()
                }
            }
            for (row in rows) {
                add(row)
                for (cell in row.components) {
                    (cell as JComponent).toolTipText = "双击编辑 Markdown 表格"
                    cell.addMouseListener(edit)
                }
            }
        }

        override fun getPreferredSize(): Dimension {
            val width = with(this@Composer) { (width - insets.left - insets.right - 2).coerceAtLeast(1) }
            var height = 0
            for (row in components) {
                val cells = (row as JPanel).components
                val w = ((width - row.insets.left - row.insets.right) / cells.size).coerceAtLeast(1)
                for (cell in cells) if (cell.width != w || cell.height == 0) cell.setSize(w, Short.MAX_VALUE.toInt())
                height += row.preferredSize.height
            }
            return Dimension(width, height)
        }

        override fun getMinimumSize() = Dimension(1, preferredSize.height)
        override fun getMaximumSize() = preferredSize
    }

    override fun getSelectedText() = if (selectionStart == selectionEnd) null else expanded(selectionStart, selectionEnd, false)

    private fun expanded(from: Int, to: Int, paths: Boolean) = buildString {
        var offset = from
        while (offset < to) {
            val run = styledDocument.getCharacterElement(offset)
            val end = minOf(to, run.endOffset)
            val table = StyleConstants.getComponent(run.attributes) as? TablePreview
            val ref = run.attributes.getAttribute(CodeReference::class.java) as? CodeReference
            when {
                table != null -> append(table.markdown)
                paths && ref != null -> append(ref.path).append(ref.attachment.suffix)
                else -> append(document.getText(offset, end - offset))
            }
            offset = end
        }
    }

    fun question(): Pair<String, List<CodeReference>> {
        val links = refreshReferences()
        return expanded(0, document.length, true).trim() to links.distinctBy { it.attachment }
    }

    // Editing any part of a label turns it into ordinary text. Never send stale offsets.
    fun refreshReferences(): List<CodeReference> = buildList {
        var offset = 0
        while (offset < document.length) {
            val run = styledDocument.getCharacterElement(offset)
            val end = minOf(run.endOffset, document.length)
            val ref = run.attributes.getAttribute(CodeReference::class.java) as? CodeReference
            if (ref != null) {
                if (document.getText(offset, end - offset) == ref.label) add(ref)
                else styledDocument.setCharacterAttributes(offset, end - offset, SimpleAttributeSet.EMPTY, true)
            }
            offset = end
        }
    }
}

private inline fun <T> clipboardData(read: () -> T): T? = try {
    read()
} catch (_: UnsupportedFlavorException) {
    null
} catch (_: IOException) {
    null
}

// Plain text owns whitespace and content. Import only emphasis, never clipboard fonts, links or resources.
private fun StyledDocument.applyClipboardStyles(start: Int, value: String, data: Transferable) {
    val flavors = data.transferDataFlavors
    val flavor = flavors.firstOrNull { it.isMimeTypeEqual("text/html") }
        ?: flavors.firstOrNull { it.isMimeTypeEqual("text/rtf") } ?: return
    val markup = clipboardData {
        flavor.getReaderForText(data).use { reader ->
            val chunk = CharArray(8192)
            buildString {
                while (true) {
                    val n = reader.read(chunk)
                    if (n < 0) break
                    if (length + n > 512 * 1024) return
                    append(chunk, 0, n)
                }
            }
        }
    } ?: return
    if (flavor.isMimeTypeEqual("text/rtf")) {
        val rich = DefaultStyledDocument()
        val emphasis = listOf(StyleConstants.Bold, StyleConstants.Italic, StyleConstants.Underline, StyleConstants.StrikeThrough)
        clipboardData { RTFEditorKit().read(StringReader(markup), rich, 0) } ?: return
        if (rich.getText(0, rich.length).removeSuffix("\n") != value.removeSuffix("\n")) return
        var i = 0
        while (i < minOf(rich.length, value.length)) {
            val run = rich.getCharacterElement(i)
            val end = minOf(run.endOffset, value.length)
            val style = SimpleAttributeSet()
            for (key in emphasis) {
                if (run.attributes.getAttribute(key) == true) style.addAttribute(key, true)
            }
            if (style.attributeCount > 0) setCharacterAttributes(start + i, end - i, style, true)
            i = end
        }
        return
    }
    applyHtml(start, value, markup)
}

private fun StyledDocument.applyHtml(start: Int, value: String, markup: String) {
    val styles = mutableListOf(SimpleAttributeSet())
    var offset = 0
    val parser = object : HTMLEditorKit.ParserCallback() {
        override fun handleStartTag(tag: HTML.Tag, attrs: MutableAttributeSet, pos: Int) {
            val style = SimpleAttributeSet(styles.last())
            val css = attrs.getAttribute(HTML.Attribute.STYLE)?.toString().orEmpty().lowercase().replace(" ", "")
            if (tag == HTML.Tag.B || tag == HTML.Tag.STRONG || "font-weight:bold" in css ||
                "font-weight:700" in css) StyleConstants.setBold(style, true)
            if (tag == HTML.Tag.I || tag == HTML.Tag.EM || "font-style:italic" in css) StyleConstants.setItalic(style, true)
            if (tag == HTML.Tag.U || "underline" in css) StyleConstants.setUnderline(style, true)
            if (tag == HTML.Tag.STRIKE || tag == HTML.Tag.S || "line-through" in css) StyleConstants.setStrikeThrough(style, true)
            if (tag == HTML.Tag.CODE || tag == HTML.Tag.PRE) StyleConstants.setBackground(style, inlineTint)
            styles += style
        }
        override fun handleEndTag(tag: HTML.Tag, pos: Int) {
            if (styles.size > 1) styles.removeAt(styles.lastIndex)
        }
        override fun handleText(data: CharArray, pos: Int) {
            val part = String(data).replace('\u00a0', ' ')
            val index = value.indexOf(part, offset)
            if (index < 0) return
            if (styles.last().attributeCount > 0) setCharacterAttributes(start + index, part.length, styles.last(), true)
            offset = index + part.length
        }
    }
    ParserDelegator().parse(StringReader(markup), parser, true)
}

// Selected reply cells use tabs for spreadsheets. Keep regular indented text intact.
private fun tableMarkdown(text: String): String {
    val lines = text.lines()
    val result = mutableListOf<String>()
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        val tabs = line.count { it == '\t' }
        var end = index + 1
        if (tabs > 0 && !line.startsWith('\t')) {
            while (end < lines.size && lines[end].count { it == '\t' } == tabs) end++
        }
        if (end == index + 1) result += line
        else for (i in index until end) {
            result += lines[i].split('\t').joinToString(" | ", "| ", " |") { it.replace("|", "\\|") }
            if (i == index) result += "|" + " --- |".repeat(tabs + 1)
        }
        index = end
    }
    return result.joinToString("\n")
}
