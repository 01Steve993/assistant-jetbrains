package dev.luke.assistant

import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Container
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.FocusEvent
import java.awt.event.MouseEvent
import javax.swing.*
import javax.swing.text.AbstractDocument
import javax.swing.text.DefaultCaret
import javax.swing.text.LabelView
import javax.swing.text.Position
import javax.swing.text.StyleConstants
import javax.swing.text.StyledEditorKit
import javax.swing.text.View
import javax.swing.text.ViewFactory

internal fun messagePane(): JTextPane = MessagePane()

// Let Swing wrap long identifiers inside narrow cells without changing the text.
internal open class MessageEditorKit : StyledEditorKit() {
    private val views = ViewFactory { element ->
        if (element.name != AbstractDocument.ContentElementName) super.getViewFactory().create(element)
        else object : LabelView(element) {
            override fun getMinimumSpan(axis: Int) = if (axis == View.X_AXIS) 0f else super.getMinimumSpan(axis)
        }
    }
    override fun getViewFactory() = views
}

internal class MessagePane : JTextPane() {
    private val selection = MessageCaret()

    init {
        editorKit = MessageEditorKit()
        isOpaque = false
        isEditable = false
        font = UIUtil.getLabelFont()
        border = JBUI.Borders.empty()
        caret = selection
        transferHandler = object : TransferHandler() {
            override fun getSourceActions(c: JComponent) = COPY
            override fun createTransferable(c: JComponent) = selection.clipboardContent()
        }
        cursor = Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR)
        bindSelectAll()
    }

    override fun updateUI() {
        super.updateUI()
        dragEnabled = false
    }

    override fun getSelectedText() = selection.joinedText() ?: super.getSelectedText()

    override fun selectAll() {
        val transcript = SwingUtilities.getAncestorOfClass(TranscriptScroll::class.java, this) as? TranscriptScroll
        if (transcript == null) return super.selectAll()
        transcript.stopFollowing()
        selection.selectTranscript(transcript.viewport.view as JComponent)
    }

    override fun copy() {
        selection.clipboardContent()?.let { CopyPasteManager.getInstance().setContents(it) }
    }

    override fun getScrollableTracksViewportWidth() = true
    override fun getMinimumSize() = Dimension(1, preferredSize.height)
    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        val resized = width != this.width
        super.setBounds(x, y, width, height)
        if (resized) revalidate()
    }
}

internal val markdownFlavor = DataFlavor("text/markdown;class=java.lang.String", "Markdown")

internal fun copyAnswer(answer: String) =
    CopyPasteManager.getInstance().setContents(ReplySelection(answer, answer, markdownFlavor))

private class ReplySelection(text: String, private val rich: String,
                             private val format: DataFlavor = DataFlavor.fragmentHtmlFlavor) : StringSelection(text) {
    override fun getTransferDataFlavors() = super.getTransferDataFlavors() + format
    override fun isDataFlavorSupported(flavor: DataFlavor) =
        flavor == format || super.isDataFlavorSupported(flavor)
    override fun getTransferData(flavor: DataFlavor) =
        if (flavor == format) rich else super.getTransferData(flavor)
}

private class MessageCaret : DefaultCaret() {
    private var range = emptyList<MessagePane>()
    private var areas = emptyList<Pair<MessagePane, Rectangle>>()

    init { updatePolicy = NEVER_UPDATE }

    // Swing clamps hits past the last glyph on a wrapped row to the preceding offset.
    private fun MessagePane.wrappedEnd(point: Point): Int? {
        val index = viewToModel2D(point)
        if (index !in 0 until document.length) return null
        val start = modelToView2D(index) ?: return null
        val next = modelToView2D(index + 1) ?: return null
        if (next.y <= start.centerY || document.getText(index, 1) == "\n") return null
        val edge = ui.modelToView2D(this, index + 1, Position.Bias.Backward) ?: return null
        return (index + 1).takeIf { edge.x > start.x && point.x >= (start.x + edge.x) / 2 }
    }

    override fun setDot(dot: Int, bias: Position.Bias) {
        clearRange()
        super.setDot(dot, bias)
    }

    override fun positionCaret(e: MouseEvent) {
        val end = (component as MessagePane).wrappedEnd(e.point) ?: return super.positionCaret(e)
        setDot(end, Position.Bias.Backward)
    }

    override fun focusLost(e: FocusEvent) {
        areas = emptyList()
        clearRange(e.oppositeComponent)
        super.focusLost(e)
    }

    override fun mouseReleased(e: MouseEvent) {
        // Swing throttles drag events outside a visible text pane. Finish at the actual release point.
        if (areas.isNotEmpty() && SwingUtilities.isLeftMouseButton(e)) moveCaret(e)
        areas = emptyList()
        super.mouseReleased(e)
    }

    // Secondary selections must not pull the scroll pane back to their own caret.
    override fun adjustVisibility(bounds: Rectangle) {
        if (component.hasFocus() && range.isEmpty()) super.adjustVisibility(bounds)
    }

    private fun clearRange(keep: java.awt.Component? = null) {
        val previous = range
        range = emptyList()
        for (pane in previous) if (pane !== component && pane !== keep) {
            pane.caret.isSelectionVisible = false
            pane.select(0, 0)
        }
    }

    override fun moveCaret(e: MouseEvent) {
        val origin = component as MessagePane
        if (e.id == MouseEvent.MOUSE_DRAGGED || e.id == MouseEvent.MOUSE_RELEASED) {
            isSelectionVisible = true
            val scroll = SwingUtilities.getAncestorOfClass(TranscriptScroll::class.java, origin) as? TranscriptScroll
            scroll?.stopFollowing()
            if (scroll != null && !origin.contains(e.point) && extend(scroll.viewport.view as JComponent, origin, e.point)) return
        }
        clearRange()
        val end = origin.wrappedEnd(e.point) ?: return super.moveCaret(e)
        moveDot(end, Position.Bias.Backward)
    }

    // Coordinates relative to the transcript stay valid as the viewport scrolls.
    private fun hitAreas(view: JComponent) = buildList<Pair<MessagePane, Rectangle>> {
        fun collect(parent: Container) {
            for (child in parent.components) {
                if (!child.isVisible) continue
                when (child) {
                    is MessagePane -> {
                        val box = if (parent is JViewport) parent else child
                        add(child to SwingUtilities.convertRectangle(box.parent, box.bounds, view))
                    }
                    is Container -> collect(child)
                }
            }
        }
        collect(view)
    }

    private fun extend(view: JComponent, origin: MessagePane, point: Point): Boolean {
        val at = SwingUtilities.convertPoint(origin, point, view)
        if (areas.isEmpty()) areas = hitAreas(view)
        val endIndex = areas.indices.minBy { i ->
            val box = areas[i].second
            val dy = maxOf(box.y - at.y, at.y - box.y - box.height + 1, 0)
            val dx = maxOf(box.x - at.x, at.x - box.x - box.width + 1, 0)
            dy.toLong() * (view.width + 1) + dx
        }
        val target = areas[endIndex].first
        if (target === origin) return false
        val pos = SwingUtilities.convertPoint(view, at, target)
        val end = target.wrappedEnd(pos) ?: target.viewToModel2D(pos)
        if (end < 0) return false
        if (target !== range.firstOrNull() && target !== range.lastOrNull()) {
            val startIndex = areas.indexOfFirst { it.first === origin }
            clearRange()
            range = (minOf(startIndex, endIndex)..maxOf(startIndex, endIndex)).map { areas[it].first }
            moveDot(if (startIndex < endIndex) origin.document.length else 0)
            for (pane in range) if (pane !== origin && pane !== target) {
                pane.select(0, pane.document.length)
                pane.caret.isSelectionVisible = true
            }
        }
        if (origin === range.first()) target.select(0, end) else target.select(end, target.document.length)
        target.caret.isSelectionVisible = true
        view.scrollRectToVisible(Rectangle(at.x, at.y, 1, 1))
        return true
    }

    fun selectTranscript(view: JComponent) {
        clearRange()
        val panes = hitAreas(view).map { it.first }
        for (pane in panes) {
            pane.select(0, pane.document.length)
            pane.caret.isSelectionVisible = true
        }
        range = panes
    }

    fun joinedText(): String? = if (range.isEmpty()) null else selectedContent(false)

    fun clipboardContent(): ReplySelection? {
        val plain = component.selectedText ?: return null
        return ReplySelection(plain, "<html><body>" + selectedContent(true) + "</body></html>")
    }

    private fun selectedContent(html: Boolean) = buildString {
        for ((i, pane) in range.ifEmpty { listOf(component as MessagePane) }.withIndex()) {
            if (i > 0) append(if (pane.parent === range[i-1].parent) "\t" else if (html) "<br>" else "\n")
            val doc = pane.styledDocument
            var start = pane.selectionStart
            if (!html) {
                append(doc.getText(start, pane.selectionEnd - start))
                continue
            }
            while (start < pane.selectionEnd) {
                val run = doc.getCharacterElement(start)
                val end = minOf(run.endOffset, pane.selectionEnd)
                var text = StringUtil.escapeXmlEntities(doc.getText(start, end - start)).replace("\n", "<br>")
                val style = run.attributes
                if (StyleConstants.isBold(style)) text = "<b>$text</b>"
                if (StyleConstants.isItalic(style)) text = "<i>$text</i>"
                if (style.isDefined(StyleConstants.Background)) text = "<code>$text</code>"
                append(text)
                start = end
            }
        }
    }
}
