package sandbox

import com.google.gson.Gson
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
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
import java.nio.file.Path

/** Exercise the same overloaded API used by References.kt, this time after breaking the callers. */
internal suspend fun signatureJourney(project: Project, root: Path, report: File) {
    val manager = FileEditorManager.getInstance(project)
    val file = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(root.resolve("data/profile/Users.kt")))
    val at = root.resolve("data/profile/Users.kt").toFile().readText().indexOf("): Long")
    val editor = withContext(Dispatchers.EDT) {
        checkNotNull(manager.openTextEditor(OpenFileDescriptor(project, file, at), true)).also {
            it.caretModel.moveToOffset(at)
        }
    }
    val predictor = project.service<NextEdits>()
    fun state(key: String) = predictor.javaClass.getDeclaredField(key).apply { isAccessible = true }.get(predictor)
    DumbService.getInstance(project).waitForSmartMode()
    withTimeout(12000) {
        while (!withContext(Dispatchers.EDT) { state("warmed") != null }) delay(40)
    }
    val start = System.nanoTime()
    val settle = withContext(Dispatchers.EDT) {
        val extra = ", source: Source"
        WriteCommandAction.runWriteCommandAction(project) {
            editor.document.insertString(at, extra)
            editor.caretModel.moveToOffset(at + extra.length)
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        state("settle") as Job
    }
    withTimeout(12000) { settle.join() }
    val plan = checkNotNull(withContext(Dispatchers.EDT) { state("plan") as? NextEditPlan })
    val elapsed = (System.nanoTime() - start) / 1000000
    val callers = mapOf(
        "app/profile/Legacy.java" to ("loadUser(id)" to "loadUser(id, profile.Source.NETWORK)"),
        "app/profile/View.kt" to ("fetch(id)" to "fetch(id, profile.Source.NETWORK)"),
        "features/profile/Feed.kt" to ("loadUser(7L)\nval reader: (Long) -> Long = ::loadUser" to
            "loadUser(7L, Source.NETWORK)\nval reader: (Long) -> Long = { loadUser(it, Source.NETWORK) }"),
        "checks/profile/UsersTest.kt" to ("loadUser(9L)" to "loadUser(9L, Source.CACHE)")
    )
    val labels = plan.sites.map { it.label }.toSet()
    check(labels == setOf("app/profile/Legacy.java:4", "app/profile/View.kt:4", "features/profile/Feed.kt:2",
        "features/profile/Feed.kt:3", "checks/profile/UsersTest.kt:2") && !plan.limited) {
        "Incorrect prior references $labels, limited=${plan.limited}"
    }
    check(plan.sites.none { it.canPreview } && service<PredictionUsage>().state.sent == 0)
    check(withContext(Dispatchers.EDT) { manager.selectedTextEditor === editor })
    val original = plan.sites.associate { it.site.path to it.site.target.snap.text }
    report.appendText("PASS Kotlin loadUser: 5/5 prior sites in ${elapsed}ms, missed=0 unrelated=0 jumps=0 inferred=0\n")

    suspend fun run(edit: Boolean, prompt: String, response: (String) -> String): TaskResult {
        val task = AssistantTask(project, settings().forMode(edit), edit,
            budget = RequestBudget("1".toBigDecimal(), "USD"), keyProvider = { "simulated" })
        task.replay = object : RequestReplay {
            override fun lookup(model: String, effort: Effort, turns: List<Turn>, outputLimit: Int): Reply {
                val context = turns.joinToString("\n") { it.content }
                check("prior declaration" in context && "missing business values" in context)
                check(labels.all { it in context } && "profile/Hidden.kt" !in context && "profile/Other.kt" !in context)
                return Reply(response(context), "stop", null)
            }
            override fun record(reply: Reply) = error("Unexpected HTTP dispatch")
            override fun opportunity(round: Int) = error("Manual model switched")
        }
        return task.run(prompt, emptyList(), emptyList(), file, {}, {})
    }
    val response = labels.joinToString("、") { "`$it`" }
    val ask = run(false, "哪些模块受影响，列出所有调用方和测试位置") { response }
    check(ask.complete && ask.proposal == null && labels.all { it in ask.text } && ask.files.containsAll(callers.keys))
    val clarification = run(true, "同步修改所有调用方") {
        """{"summary":"业务调用和测试分别应传入哪种 source？","edits":[]}"""
    }
    check(clarification.proposal == null && "source" in clarification.text)
    var round = 0
    val gson = Gson()
    val edit = run(true, "同步修改所有调用方，包括方法引用。业务调用传 Source.NETWORK，测试传 Source.CACHE。") { context ->
        when (++round) {
            1 -> gson.toJson(mapOf("tools" to callers.keys.map { mapOf("tool" to "read_file", "query" to it) }))
            2 -> gson.toJson(mapOf("summary" to "同步调用和测试", "edits" to callers.map { (path, code) ->
                val id = checkNotNull(Regex("""(F\d+) ${Regex.escape(path)} L1-""").find(context)) { "No ID: $path" }
                mapOf("op" to "modify", "id" to id.groupValues[1], "before" to code.first, "after" to code.second)
            }))
            else -> error("Additional correction for the exact proposal")
        }
    }
    val proposal = checkNotNull(edit.proposal) { edit.text }
    check(proposal.files.map { it.path }.toSet() == callers.keys)
    withContext(Dispatchers.EDT) {
        val userChange = editor.document.text
        fun assertCallers(accepted: Boolean) {
            check(editor.document.text == userChange)
            for (site in plan.sites) {
                val path = site.site.path
                val (from, to) = callers.getValue(path)
                val before = original.getValue(path)
                check(site.site.target.document.text == if (accepted) before.replace(from, to) else before)
            }
        }
        assertCallers(false)
        val first = plan.sites.first().site.target.file
        manager.openTextEditor(OpenFileDescriptor(project, first), true)
        val handle = checkNotNull(manager.getSelectedEditor(first))
        val diff = ReviewFile(proposal)
        manager.openFile(diff, true)
        check(manager.getEditors(diff).any { it is ReviewEditor })
        manager.closeFile(diff)
        assertCallers(false)
        check(proposal.decide(project, true))
        assertCallers(true)
        val undo = UndoManager.getInstance(project)
        check(undo.isUndoAvailable(handle))
        undo.undo(handle)
        assertCallers(false)
    }
    report.appendText("PASS replayed impact citations, value clarification, 4-file native Diff, one acceptance and one undo preserving unsaved signature\n")
}
