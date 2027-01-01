package sandbox

import com.google.gson.JsonParser
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import dev.luke.assistant.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

suspend fun verificationTest(project: Project, root: Path, report: File) {
    val fs = ProjectFiles(project, project.policy())
    val source = "app/signup_input.py"
    val search = ProjectSearch(fs)
    val file = checkNotNull(search.resolve(source))
    val doc = readAction { checkNotNull(FileDocumentManager.getInstance().getDocument(file)) }
    val disk = Files.readString(root.resolve(source))
    val unsaved = "# user draft\n$disk"
    withContext(Dispatchers.EDT) {
        WriteCommandAction.runWriteCommandAction(project) { doc.setText(unsaved) }
    }
    search.excerpt(file, 1, 100, 3000)
    suspend fun candidate(logic: String): Proposal = checkNotNull(buildProposal(fs, search.read, JsonParser.parseString("""
        {"edits":[{"op":"modify","id":"F1","before":"return True","after":"from verify_email import valid\n    return valid(email)"},
                  {"op":"create","path":"app/verify_email.py","after":"def valid(email):\n    return $logic\n"}]}
    """).asJsonObject))
    val verifier = project.service<ProjectVerification>()
    val tests = RunCommand("python3", listOf("-m", "unittest", "discover"), "app")
    val bad = candidate("True")
    val good = candidate("'@' in email")
    val recommendation = verifier.suggest(good)
    check(recommendation.command?.display() == tests.display() && recommendation.command.cwd == "app") { recommendation }
    suspend fun run(proposal: Proposal, allowed: Boolean) = verifier.verify(tests, RunSite.COPY, proposal) { request ->
        check(!javax.swing.SwingUtilities.isEventDispatchThread())
        check(request.directory.fileName.toString() == "app")
        check(Files.readString(request.directory.resolve("signup_input.py")).startsWith("# user draft\n"))
        check(!Files.exists(request.directory.resolve("../data/.env")))
        if (allowed) RunApproval.ONCE else RunApproval.DENY
    }
    check(run(bad, false).state == CheckState.DENIED)
    val failed = run(bad, true)
    check(failed.state == CheckState.FAILED && failed.tests == 1) { failed }
    val result = run(good, true)
    check(result.state == CheckState.PASSED && result.tests == 1 && result.version != failed.version) { result }
    check(!Files.exists(root.resolve("app/verify_email.py")))
    check(Files.readString(root.resolve(source)) == disk && readAction { doc.text } == unsaved)
    report.appendText("PASS real IDE unsaved overlay, denied launch, failing and repaired Python tests before review\n")
    withContext(Dispatchers.EDT) {
        val manager = FileEditorManager.getInstance(project)
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            val diff = ReviewFile(good)
            manager.openFile(diff, true)
            check(manager.getEditors(diff).any { it is ReviewEditor })
            manager.closeFile(diff)
            check(good.count == 2 && doc.text == unsaved)
            report.appendText("PASS opening the validated candidate in a native Diff preserved drafts and decisions\n")
        }
        check(good.decide(project, true))
    }
    check(Files.exists(root.resolve("app/verify_email.py")))
    val noSave = verifier.verify(tests, RunSite.CURRENT, good, confirmSave = { paths ->
        check(source in paths)
        false
    }) { error("Current project ran with unsaved edits") }
    check(noSave.state == CheckState.NOT_RUN)
    val accepted = verifier.verify(tests, RunSite.CURRENT, good, confirmSave = { source in it }) {
        check(it.directory == root.resolve("app") && !it.reusable)
        RunApproval.ONCE
    }
    check(accepted.state == CheckState.PASSED && accepted.tests == 1) { accepted }
    check(Files.readString(root.resolve(source)).startsWith("# user draft"))
    withContext(Dispatchers.EDT) {
        WriteCommandAction.runWriteCommandAction(project) { doc.insertString(0, "# new user edit\n") }
    }
    val stale = verifier.verify(tests, RunSite.CURRENT, good, confirmSave = { error("Stale edit saved") }) {
        error("Accepted version no longer on disk")
    }
    check(stale.state != CheckState.PASSED && stale.exitCode == null)
    report.appendText("PASS explicit save before current-project testing and refused changed accepted snapshot\n")
}
