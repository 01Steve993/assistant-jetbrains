package sandbox

import com.google.gson.JsonParser
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.project.Project
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Path
import java.nio.file.Files

suspend fun fileTest(project: Project, root: Path, report: File) {
    val fs = ProjectFiles(project, project.policy())
    suspend fun parse(ops: String): Proposal? {
        val search = ProjectSearch(fs)
        for (name in listOf("old","obsolete","moving","caller")) {
            search.excerpt(checkNotNull(search.resolve("data/$name.py")),1,100,2000)
        }
        return buildProposal(fs, search.read, JsonParser.parseString("""{"edits":[$ops]}""").asJsonObject)
    }
    for (path in listOf("../out.py","/abs","data/old.py","data/.env","data/.idea/x.py","data/binary.dat","data/asset.png")) {
        check(runCatching { parse("""{"op":"create","path":"$path","after":"bad"}""") }.exceptionOrNull() is ServiceProblem)
    }
    report.appendText("PASS traversal, overwrite and excluded destinations refused\n")
    for (ext in listOf("kt", "java", "py")) {
        check(parse("""{"op":"create","path":"data/Added.$ext","after":"// example"}""") != null)
    }
    report.appendText("PASS cross-language source destinations when the IDE has no dedicated file type\n")
    val conflict = checkNotNull(parse("""
        {"op":"modify","id":"F1","before":"return 1","after":"return 2"},
        {"op":"move","id":"F3","path":"app/blocked/other.py"}
    """))
    withContext(Dispatchers.EDT) {
        val doc = checkNotNull(conflict.files.first().target).document
        val original = doc.text
        val stamp = doc.modificationStamp
        check(runCatching { conflict.decide(project, true) }.exceptionOrNull() is IllegalStateException)
        check(doc.modificationStamp != stamp && doc.text == original && conflict.count == 2)
        check(Files.exists(root.resolve("data/moving.py")) && !Files.exists(root.resolve("app/blocked/other.py")))
        check(Files.readString(root.resolve("app/blocked/moving.py")) == "# occupied")
        report.appendText("PASS mid-batch move failure rolled back the first document and preserved the occupied path\n")
    }
    val task = checkNotNull(parse("""
        {"op":"rename","id":"F1","path":"data/renamed.py","group":"refs"},
        {"op":"modify","id":"F4","before":"data.old","after":"data.renamed","group":"refs"},
        {"op":"delete","id":"F2"},
        {"op":"move","id":"F3","path":"app/moving.py"},
        {"op":"create","path":"app/generated/new_test.py","after":"assert True\n"}
    """))
    val verify = project.getService(ProjectVerification::class.java)
    val copy = verify.verify(RunCommand("python3", listOf("--version")), RunSite.COPY, task) { preview ->
        fun present(name: String) = Files.isRegularFile(preview.directory.resolve(name))
        check(listOf("data/renamed.py", "app/moving.py", "app/generated/new_test.py").all(::present))
        check(listOf("data/old.py", "data/moving.py", "data/obsolete.py", "data/.env").none(::present))
        check("data.renamed" in Files.readString(preview.directory.resolve("data/caller.py")))
        RunApproval.DENY
    }
    check(copy.state == CheckState.DENIED) { copy }
    report.appendText("PASS all five file operations materialized together in the disposable project before approval\n")
    fun exists(path: String) = Files.exists(root.resolve(path))
    val caller = checkNotNull(task.files.single { it.path.endsWith("caller.py") }.target)
    withContext(Dispatchers.EDT) {
        check(!task.decide(project, true, task.files.first()))
        check(!task.decide(project,true) { check("data/obsolete.py" in it); false })
        check(task.count == 5 && exists("data/obsolete.py") && !exists("app/moving.py"))
        report.appendText("PASS related imports and rename guarded, cancellation of deletion leaves batch untouched\n")
        report.appendText("IDE local history: " + com.intellij.history.LocalHistory.getInstance().isUnderControl(caller.file) + "\n")
        check(task.decide(project,true) { true })
        check(exists("data/renamed.py") && !exists("data/old.py") && !exists("data/obsolete.py"))
        check(exists("app/moving.py") && !exists("data/moving.py") && exists("app/generated/new_test.py"))
        check("data.renamed" in caller.document.text)
        report.appendText("PASS create, modify, rename, move and confirmed delete in one command\n")
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            report.appendText("SKIP structural undo requires graphical IDE local history\n")
            return@withContext
        }
        val manager = FileEditorManager.getInstance(project)
        manager.openTextEditor(OpenFileDescriptor(project,caller.file),true)
        val editor = checkNotNull(manager.getSelectedEditor(caller.file))
        val undo = UndoManager.getInstance(project)
        check(undo.isUndoAvailable(editor))
        undo.undo(editor)
        check(exists("data/old.py") && exists("data/obsolete.py") && exists("data/moving.py") &&
            !exists("data/renamed.py") && !exists("app/moving.py") && !exists("app/generated/new_test.py") &&
            "data.old" in caller.document.text)
        report.appendText("PASS single undo restored all five operation types\n")
    }
}
