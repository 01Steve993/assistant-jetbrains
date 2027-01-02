package sandbox

import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Path
import java.awt.Component
import java.awt.Container
import javax.swing.AbstractButton

internal fun nextEditFiles(root: Path) {
    root.resolve("data/forecast").toFile().mkdirs()
    root.resolve("app/forecast").toFile().mkdirs()
    fun put(name: String, text: String) = root.resolve(name).toFile().writeText(text)
    put("data/forecast/Api.kt", "package forecast\nfun forecast(id: Long): Long = id\n")
    put("app/forecast/View.kt", "package forecast\nfun show(id: Long, source: String) = forecast(id)\n")
    put("data/forecast/Api.java", "package forecast;\npublic class Api {\n  public static long predict(long id) { return id; }\n}\n")
    put("app/forecast/View.java", "package forecast;\nclass View {\n  long show(long id, String source) { return Api.predict(id); }\n}\n")
    put("data/weather.py", "def forecast(uid):\n    return uid\n")
    put("app/welcome.py", "from weather import forecast\n\ndef show(uid, source):\n    return forecast(uid)\n")
    put("app/forecast/Quote.kt", "package forecast\nfun quote(\n    id: Long\n): Long = id\n" +
        "fun firstQuote(id: Long, source: String) = quote(id)\nfun lastQuote(id: Long, source: String) = quote(id)\n")
    put("app/forecast/Quote.java", "package forecast;\nclass Quote {\n  long quote(\n    long id\n) { return id; }\n" +
        "  long firstQuote(long id, String source) { return quote(id); }\n" +
        "  long lastQuote(long id, String source) { return quote(id); }\n}\n")
    put("app/Quote.py", "def quote(\n    id\n):\n    return id\n\ndef first_quote(id, source):\n    return quote(id)\n" +
        "\ndef last_quote(id, source):\n    return quote(id)\n")
    inferenceFiles(root)
}

internal suspend fun nextEditTest(project: Project, root: Path, extension: String, report: File) {
    val (source, target, added) = when (extension) {
        "kt" -> Triple("data/forecast/Api.kt", "app/forecast/View.kt", ", source: String")
        "java" -> Triple("data/forecast/Api.java", "app/forecast/View.java", ", String source")
        else -> Triple("data/weather.py", "app/welcome.py", ", source")
    }
    val manager = FileEditorManager.getInstance(project)
    val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(source)))
    val caller = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(target)))
    val offset = root.resolve(source).toFile().readText().indexOf(')')
    val previous = settings()
    val profile = Profile(Backend.COMPATIBLE, "http://127.0.0.1:1/v1", "no-external")
    service<Settings>().loadState(Config(profile, profile, dataConsent = true, configured = true))
    try {
        val editor = withContext(Dispatchers.EDT) {
            checkNotNull(manager.openTextEditor(OpenFileDescriptor(project, file, offset), true)).also {
                it.caretModel.moveToOffset(offset)
            }
        }
        DumbService.getInstance(project).waitForSmartMode()
        // The opening action is also available through Find Action, without taking Tab.
        val action = checkNotNull(ActionManager.getInstance().getAction("dev.luke.assistant.nextEdit")) {
            "No next-edit navigation action after changing a declaration"
        }
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.EDITOR, editor).build()
        fun event() = AnActionEvent.createEvent(action, context, null, ActionPlaces.KEYBOARD_SHORTCUT, ActionUiKind.NONE, null)
        val service = project.service<NextEdits>()
        fun field(name: String) = service.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(service)
        fun buttons(component: Component): List<AbstractButton> = when (component) {
            is AbstractButton -> listOf(component)
            is Container -> component.components.flatMap(::buttons)
            else -> emptyList()
        }
        fun preview() {
            val strip = checkNotNull(field("strip"))
            val row = strip.javaClass.getDeclaredField("row").apply { isAccessible = true }.get(strip) as Component
            buttons(row).first { it.text == "预览改动" }.doClick()
        }
        withTimeout(16000) {
            while (!withContext(Dispatchers.EDT) { field("warmed") != null }) delay(30)
        }
        val changedAt = System.nanoTime()
        withContext(Dispatchers.EDT) {
            check(!event().also { action.update(it) }.presentation.isEnabled)
            WriteCommandAction.runWriteCommandAction(project) {
                editor.document.insertString(offset, added)
                editor.caretModel.moveToOffset(offset + added.length)
            }
        }
        withTimeout(6500) {
            while (!withContext(Dispatchers.EDT) { event().also { action.update(it) }.presentation.isEnabled }) delay(30)
        }
        withContext(Dispatchers.EDT) {
            val hint = field("plan") as NextEditPlan
            check(!hint.limited && hint.sites.first().canPreview) {
                "Expected a definite local edit. limited=${hint.limited}, ${hint.sites.map { it.label to it.edit }}"
            }
            report.appendText("PASS first location and local suggestion in ${(System.nanoTime()-changedAt)/1000000}ms\n")
            action.actionPerformed(event())
            val next = checkNotNull(manager.selectedTextEditor)
            check(FileDocumentManager.getInstance().getFile(next.document) == caller)
            check(next.document.text == root.resolve(target).toFile().readText())
            val original = next.document.text
            val active = manager.getSelectedEditor(caller)
            preview()
            val diff = manager.selectedEditor?.file as ReviewFile
            check(diff.proposal.files.single().path == target)
            check(next.document.text == original)
            check(diff.proposal.decide(project, true))
            check(next.document.text == original.replace(if (extension == "py") "forecast(uid)" else if (extension == "kt")
                "forecast(id)" else "predict(id)", if (extension == "py") "forecast(uid, source)" else if (extension == "kt")
                "forecast(id, source)" else "predict(id, source)"))
            manager.closeFile(diff)
            val undo = UndoManager.getInstance(project)
            check(undo.isUndoAvailable(active))
            undo.undo(active)
            check(next.document.text == original)
            check(com.intellij.openapi.components.service<PredictionUsage>().state.sent == 0)
        }
        report.appendText("PASS signature change → explicit jump to $target, preview, accept, undo, no model request\n")
        val local = if (extension == "py") "app/Quote.py" else "app/forecast/Quote.$extension"
        val sourceFile = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(local)))
        val at = root.resolve(local).toFile().readText().indexOf("\n)")
        val inside = withContext(Dispatchers.EDT) {
            checkNotNull(manager.openTextEditor(OpenFileDescriptor(project, sourceFile, at), true)).also {
                it.caretModel.moveToOffset(at)
            }
        }
        check(withTimeoutOrNull(6000) {
            while (!withContext(Dispatchers.EDT) { field("warmed") != null }) delay(30)
            true
        } == true) { "No declaration identity on a continuation line" }
        suspend fun insert(at: Int, value: String): NextEditPlan {
            val wait = withContext(Dispatchers.EDT) {
                WriteCommandAction.runWriteCommandAction(project) {
                    inside.document.insertString(at, value)
                    inside.caretModel.moveToOffset(at + value.length)
                }
                com.intellij.psi.PsiDocumentManager.getInstance(project).commitAllDocuments()
                field("settle") as Job
            }
            withTimeout(8000) { wait.join() }
            return checkNotNull(withContext(Dispatchers.EDT) { field("plan") as? NextEditPlan }) {
                "Missing site after a same-file edit at $at"
            }
        }
        val initial = insert(at, added)
        check(initial.sites.size == 2 && initial.sites.all { it.canPreview })
        val first = checkNotNull(initial.sites.first().edit)
        withContext(Dispatchers.EDT) { service.jump() }
        val following = insert(first.start, checkNotNull(first.replacement))
        val remaining = following.sites.single()
        check(remaining.canPreview && remaining.site.range.first == inside.document.text.lastIndexOf("quote(id)"))
        check(service<PredictionUsage>().state.sent == 0)
        report.appendText("PASS multiline declaration and successive same-file edits with updated offsets, no model requests\n")
        if (extension != "py") signatureJourney(project, root, report)
        predictionTest(project, root, extension, report)
    } finally {
        service<Settings>().loadState(previous)
    }
}
