package sandbox

import com.intellij.codeInsight.inline.completion.InlineCompletion
import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.codeInsight.inline.completion.editor.InlineCompletionEditorType
import com.intellij.codeInsight.inline.completion.session.InlineCompletionContext
import com.intellij.codeInsight.lookup.LookupArranger
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import kotlinx.coroutines.*
import java.io.File

@Suppress("DEPRECATION")
suspend fun nativeTest(editor: Editor, offset: Int, report: File) = withContext(Dispatchers.EDT) {
    val life = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
    val installed = InlineCompletion.getHandlerOrNull(editor) == null
    if (installed) InlineCompletion.install(editor as com.intellij.openapi.editor.ex.EditorEx, life)
    val handler = checkNotNull(InlineCompletion.getHandlerOrNull(editor)) { "Native handler unavailable" }
    editor.caretModel.moveToOffset(offset)
    editor.selectionModel.removeSelection()
    delay(250)
    report.appendText("Editor type " + InlineCompletionEditorType.get(editor) + "\n")
    val before = editor.document.text
    suspend fun show(automatic: Boolean) {
        val event = if (automatic) InlineCompletionEvent.DocumentChange(
            com.intellij.codeInsight.inline.completion.TypingEvent.OneSymbol('.', offset - 1), editor)
            else InlineCompletionEvent.DirectCall(editor, editor.caretModel.currentCaret)
        check(dev.luke.assistant.InlineProvider().isEnabled(event))
        checkNotNull(event.toRequest())
        InlineCompletionEditorType.withForced(editor, InlineCompletionEditorType.MAIN_EDITOR) {
            handler.invokeEvent(event)
        }
        val session = com.intellij.codeInsight.inline.completion.session.InlineCompletionSession.getOrNull(editor)
        check(session?.provider is dev.luke.assistant.InlineProvider) { "Unexpected provider: " + session?.provider?.javaClass }
        withTimeout(6000) {
            while (InlineCompletionContext.getOrNull(editor)?.textToInsert() != "load()") delay(50)
        }
    }
    val start = System.nanoTime()
    show(true)
    check((System.nanoTime() - start) / 1000000 >= 240)
    report.appendText("PASS native document-change trigger and debounce\n")
    handler.cancel()
    check(editor.document.text == before)
    val manager = LookupManager.getInstance(checkNotNull(editor.project))
    val lookup = manager.createLookup(editor, arrayOf(LookupElementBuilder.create("loadUser")), "",
        LookupArranger.DefaultArranger())
    try {
        check(LookupManager.getActiveLookup(editor) === lookup)
        show(true)
        check(LookupManager.getActiveLookup(editor) === lookup)
        handler.cancel()
        check(editor.document.text == before)
        show(false)
        check(LookupManager.getActiveLookup(editor) === lookup)
        report.appendText("PASS automatic and manual suggestions with an active IDE lookup\n")
        WriteCommandAction.runWriteCommandAction(editor.project) { handler.insert() }
        check(LookupManager.getActiveLookup(editor) == null)
    } finally {
        LookupManager.getActiveLookup(editor)?.hideLookup(true)
    }
    check(editor.document.text == before.take(offset) + "load()" + before.drop(offset))
    if (installed) InlineCompletion.remove(editor)
    life.cancel()
    report.appendText("PASS native session cancel and insert exactly once\n")
}
