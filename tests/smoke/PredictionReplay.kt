package sandbox

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiDocumentManager
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.io.File

private data class Step(val id: String, val file: String, val offset: Int, val before: String, val after: String)
private data class Observation(val id: String, val candidates: List<String>, val ms: Long, val calls: Int, val moved: Boolean,
                               val verifiedBefore: Int?, val partial: Boolean?)

internal suspend fun predictionReplay(project: Project, report: File) {
    val manager = FileEditorManager.getInstance(project)
    val folder = report.parentFile
    val steps = Gson().fromJson(folder.resolve("steps.json").readText(), Array<Step>::class.java)
    val previous = settings()
    val profile = Profile(Backend.COMPATIBLE, "http://127.0.0.1:1/v1", "no-external")
    service<Settings>().loadState(Config(profile, profile, dataConsent = true, configured = true))
    val predictions = project.service<NextEdits>()
    val usage = service<PredictionUsage>()
    fun field(name: String) = predictions.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(predictions)
    val observations = mutableListOf<Observation>()
    try {
        for (step in steps) {
            val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByPath(project.basePath + "/" + step.file))
            DumbService.getInstance(project).waitForSmartMode()
            val editor = withContext(Dispatchers.EDT) {
                val editor = checkNotNull(manager.openTextEditor(OpenFileDescriptor(project, file, step.offset), true))
                editor.caretModel.moveToOffset(step.offset)
                PsiDocumentManager.getInstance(project).commitAllDocuments()
                editor
            }
            val doc = editor.document
            val original = doc.text
            check(original.startsWith(step.before, step.offset))
            val calls = usage.state.sent
            delay(180)
            withTimeout(8000) { withContext(Dispatchers.EDT) { field("prepare") as? Job }?.join() }
            val prior = withContext(Dispatchers.EDT) {
                field("warmed")?.let { value ->
                    value.javaClass.getDeclaredField("evidence").apply { isAccessible = true }.get(value) as? ReferenceResult
                }
            }
            val start = System.nanoTime()
            val settle = withContext(Dispatchers.EDT) {
                WriteCommandAction.runWriteCommandAction(project) {
                    doc.replaceString(step.offset, step.offset + step.before.length, step.after)
                    editor.caretModel.moveToOffset(step.offset + step.after.length)
                }
                PsiDocumentManager.getInstance(project).commitAllDocuments()
                field("settle") as? Job
            }
            withTimeout(8000) { settle?.join() }
            withContext(Dispatchers.EDT) {
                val plan = field("plan") as? NextEditPlan
                val proposals = plan?.sites.orEmpty().map { it.label }
                observations += Observation(step.id, proposals, (System.nanoTime() - start) / 1_000_000,
                    usage.state.sent - calls, manager.selectedTextEditor !== editor, prior?.references?.size, prior?.partial)
                check(doc.text == original.replaceRange(step.offset, step.offset + step.before.length, step.after))
                predictions.invalidate()
                WriteCommandAction.runWriteCommandAction(project) { doc.setText(original) }
                PsiDocumentManager.getInstance(project).commitAllDocuments()
                manager.closeFile(file)
            }
        }
    } finally {
        service<Settings>().loadState(previous)
    }
    folder.resolve("locations.json").writeText(Gson().toJson(observations))
    // Open the hidden callers only after all editor observations have finished.
    val expected = JsonParser.parseString(folder.resolve("expected.json").readText()).asJsonObject
    fun targets(row: Observation) = expected[row.id].asJsonArray.map { it.asString }
    val predictable = observations.filter { targets(it).isNotEmpty() }
    val proposed = observations.filter { it.candidates.isNotEmpty() }
    val right = proposed.filter { it.candidates.first() in targets(it) }
    val wrong = proposed - right.toSet()
    val noise = observations.size - predictable.size
    val missing = predictable.sumOf { (targets(it) - it.candidates.toSet()).size }
    val times = right.map { it.ms }.sorted()
    val p95 = if (times.isEmpty()) null else times[(95 * times.size - 1) / 100]
    val message = "hidden caller replay predictable=${predictable.size} total=${steps.size} preserved=$noise " +
        "shown=${proposed.size} firstCorrect=${right.size} falsePositives=${wrong.size} missingSites=$missing " +
        "sent=${observations.sumOf { it.calls }} moved=${observations.count { it.moved }} p95Ms=$p95"
    report.appendText("$message\n")
    check(predictable.isNotEmpty() && noise > 0 && right.size * 2 >= predictable.size &&
        right.size * 10 >= proposed.size * 9 && observations.none { it.calls != 0 || it.moved } &&
        wrong.none { targets(it).isEmpty() }) { message }
    report.appendText("PASS hidden-call first location, no automatic jumps and no extra model requests\n")
}
