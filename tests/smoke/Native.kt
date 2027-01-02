package sandbox

import com.intellij.codeInsight.inline.completion.InlineCompletion
import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.codeInsight.inline.completion.editor.InlineCompletionEditorType
import com.intellij.codeInsight.inline.completion.session.InlineCompletionContext
import com.intellij.codeInsight.lookup.LookupArranger
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import dev.luke.assistant.ProjectSettings
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.keymap.KeymapUtil
import dev.luke.assistant.Settings
import dev.luke.assistant.settings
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
    val project = checkNotNull(editor.project)
    var attempt = 0
    suspend fun show(automatic: Boolean, expected: String = "load()") {
        attempt++
        val versions = project.service<dev.luke.assistant.ProjectChanges>().version
        val revision = versions.value
        val stamp = editor.document.modificationStamp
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
        check(withTimeoutOrNull(6000) {
            while (InlineCompletionContext.getOrNull(editor)?.textToInsert() != expected) delay(50)
            true
        } == true) {
            val length = InlineCompletionContext.getOrNull(editor)?.textToInsert()?.length
            "Suggestion $attempt length=$length expected=${expected.length} revision=$revision/${versions.value} " +
                "stamp=$stamp/${editor.document.modificationStamp} caret=${editor.caretModel.offset}/$offset " +
                project.service<dev.luke.assistant.InlineState>().last
        }
    }
    val start = System.nanoTime()
    show(true)
    check((System.nanoTime() - start) / 1000000 >= 240)
    report.appendText("PASS native document-change trigger and debounce\n")
    handler.cancel()
    check(editor.document.text == before)
    val all = IdeActions.ACTION_INSERT_INLINE_COMPLETION
    val line = IdeActions.ACTION_INSERT_INLINE_COMPLETION_LINE
    val keymap = KeymapManager.getInstance().activeKeymap
    val context = SimpleDataContext.builder().add(CommonDataKeys.EDITOR, editor)
        .add(CommonDataKeys.PROJECT, editor.project).add(PlatformCoreDataKeys.CONTEXT_COMPONENT, editor.contentComponent).build()
    fun press(id: String, enabled: Boolean = true) {
        val action = checkNotNull(ActionManager.getInstance().getAction(id))
        val event = AnActionEvent.createEvent(action, context, null, ActionPlaces.KEYBOARD_SHORTCUT, ActionUiKind.NONE, null)
        action.update(event)
        check(event.presentation.isEnabled == enabled) { "$id enabled should be $enabled" }
        if (enabled) action.actionPerformed(event)
    }
    val hint = dev.luke.assistant.InlineProvider().providerPresentation.getTooltip(editor.project) as javax.swing.JLabel
    val shortcuts = listOf(all, line).map { KeymapUtil.getFirstKeyboardShortcutText(it) }
    check(shortcuts.distinct().size == 2 && shortcuts.all { it.isNotBlank() && it in hint.text })
    report.appendText("PASS " + keymap.name + " " + hint.text + "\n")
    press(line, false)
    val config = settings()
    service<Settings>().loadState(config.copy(fill = config.fill.copy(model = "line-accept")))
    val suggestion = "load()\n    second()\n    third()"
    fun checkInserted(inserted: String) {
        check(editor.document.text == before.take(offset) + inserted + before.drop(offset))
        check(editor.caretModel.offset == offset + inserted.length)
    }
    suspend fun accept(actions: List<String>) {
        show(true, suggestion)
        val session = checkNotNull(InlineCompletionContext.getOrNull(editor))
        for ((i, action) in actions.withIndex()) {
            press(action)
            val remaining = if (action == all) "" else suggestion.lines().drop(i + 1).joinToString("\n").trimStart()
            withTimeout(2000) {
                while (InlineCompletionContext.getOrNull(editor)?.textToInsert().orEmpty() != remaining) delay(25)
            }
            if (remaining.isNotEmpty()) check(InlineCompletionContext.getOrNull(editor) === session)
            checkInserted(suggestion.removeSuffix(remaining))
        }
        if (actions == listOf(line)) {
            handler.cancel()
            checkInserted("load()\n    ")
        }
        press(line, false)
        WriteCommandAction.runWriteCommandAction(editor.project) { editor.document.setText(before) }
        editor.caretModel.moveToOffset(offset)
    }
    accept(listOf(all))
    accept(listOf(line, line, line))
    accept(listOf(line, all))
    accept(listOf(line))
    val peer = when (FileDocumentManager.getInstance().getFile(editor.document)?.extension) {
        "py" -> "order_profile.py"
        "java" -> "OrderProfile.java"
        else -> "OrderProfileViewModel.kt"
    }
    val file = checkNotNull(LocalFileSystem.getInstance().findFileByPath("${project.basePath}/app/$peer"))
    val doc = checkNotNull(FileDocumentManager.getInstance().getDocument(file))
    val peerText = doc.text
    val options = project.service<ProjectSettings>()
    val policy = options.state
    val active = settings()
    for (action in listOf(all, line)) {
        show(true, suggestion)
        WriteCommandAction.runWriteCommandAction(project) { doc.insertString(0, "\n") }
        press(action, false)
        checkInserted("")
        WriteCommandAction.runWriteCommandAction(project) { doc.setText(peerText) }
        show(true, suggestion)
        service<Settings>().loadState(config)
        press(action, false)
        checkInserted("")
        service<Settings>().loadState(active)
        show(true, suggestion)
        options.loadState(policy.copy(enabled = false))
        press(action, false)
        checkInserted("")
        options.loadState(policy)
    }
    report.appendText("PASS visible suggestions cancelled before native full or line insert on peer, service or policy change\n")
    val ignore = checkNotNull(LocalFileSystem.getInstance().findFileByPath("${project.basePath}/app/.aiignore"))
    val rules = ignore.toNioPath().toFile()
    val initial = rules.readText()
    show(true, suggestion)
    try {
        rules.writeText(initial + "\n$peer\n")
        withContext(Dispatchers.IO) { ignore.refresh(false, false) }
        press(all, false)
        press(line, false)
        checkInserted("")
    } finally {
        rules.writeText(initial)
        withContext(Dispatchers.IO) { ignore.refresh(false, false) }
    }
    report.appendText("PASS external exclusion change withdraws preview before full or line acceptance\n")
    if (before.getOrNull(offset) == '\n') {
        service<Settings>().loadState(config.copy(fill = config.fill.copy(model = "live-first")))
        show(true, "load()")
        press(all)
        checkInserted("load()")
        WriteCommandAction.runWriteCommandAction(project) { editor.document.setText(before) }
        editor.caretModel.moveToOffset(offset)
        service<Settings>().loadState(config.copy(fill = config.fill.copy(model = "late-filter")))
        show(true, "load()")
        withTimeout(3500) { while (InlineCompletionContext.getOrNull(editor) != null) delay(25) }
        press(all, false)
        checkInserted("")
        report.appendText("PASS first native line can be inserted early, late filtered stream withdraws preview\n")
    }
    service<Settings>().loadState(config)
    report.appendText("PASS native full, line by line, line then full, and cancel remaining completion\n")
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
