package dev.luke.assistant

import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.actions.PasteAction
import com.intellij.openapi.project.DumbAwareAction
import java.awt.event.KeyEvent
import javax.swing.JTextPane
import javax.swing.KeyStroke

// macOS can map Ctrl+A to the start of a line. Keep the override local to the focused sidebar pane.
internal fun JTextPane.bindSelectAll() {
    fun shortcut(mask: Int) = KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_A, mask), null)
    val shortcuts = CustomShortcutSet(shortcut(KeyEvent.CTRL_DOWN_MASK), shortcut(KeyEvent.META_DOWN_MASK))
    DumbAwareAction.create { selectAll() }.registerCustomShortcutSet(shortcuts, this)
}

// JetBrains' text component adapter considers JTextPane single-line and skips its TransferHandler.
internal abstract class SidebarAction(private val next: EditorActionHandler) : EditorActionHandler() {
    override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext) =
        next.isEnabled(editor, caret, dataContext)

    override fun executeInCommand(editor: Editor, dataContext: DataContext) = next.executeInCommand(editor, dataContext)
    override fun getCommandGroupId(editor: Editor) = next.getCommandGroupId(editor)

    override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext) {
        val pane = editor.contentComponent
        if ((pane is Composer || pane is MessagePane) && handle(pane, dataContext)) return
        next.execute(editor, caret, dataContext)
    }

    protected abstract fun handle(pane: JTextPane, context: DataContext): Boolean
}

internal class SidebarPaste(next: EditorActionHandler) : SidebarAction(next) {
    override fun handle(pane: JTextPane, context: DataContext): Boolean {
        if (pane !is Composer) return false
        val provider = PasteAction.TRANSFERABLE_PROVIDER.getData(context)
        if (provider == null) pane.paste()
        else provider.produce()?.let { pane.transferHandler.importData(pane, it) }
        return true
    }
}

internal class SidebarCopy(next: EditorActionHandler) : SidebarAction(next) {
    override fun handle(pane: JTextPane, context: DataContext): Boolean {
        if (pane.selectionStart == pane.selectionEnd) return false
        pane.copy()
        return true
    }
}

internal class SidebarSelectAll(next: EditorActionHandler) : SidebarAction(next) {
    override fun handle(pane: JTextPane, context: DataContext): Boolean {
        pane.selectAll()
        return true
    }
}
