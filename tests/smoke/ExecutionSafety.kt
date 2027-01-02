package sandbox

import com.google.gson.JsonParser
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

internal suspend fun executionSafety(files: ProjectFiles, report: File) {
    val project = files.project
    val results = mutableListOf<String>()
    fun expect(ok: Boolean, label: String) {
        if (!ok) results += label
    }
    val credentials = service<Settings>()
    val config = credentials.state
    val endpoint = config.target(true)
    suspend fun revokeAt(stage: String, prompt: String, history: List<Exchange>, sent: Int) {
        var key = "synthetic-one"
        val job = AssistantTask(project, endpoint, false, newSession = true, keyProvider = { key })
        val thrown = runCatching {
            job.run(prompt, history, emptyList(), null, { if (it.startsWith(stage)) key = "synthetic-two" }, {})
        }.exceptionOrNull()
        expect(key == "synthetic-two" && thrown is ServiceProblem && job.metrics().rounds == sent,
            "changed key at $stage, sent ${job.metrics().rounds}")
    }
    revokeAt("第 2 轮", "列出 label_for 的声明及所有调用行", emptyList(), 1)
    try {
        credentials.loadState(config.withWindow(endpoint, 4096))
        val past = List(9) { i ->
            Exchange("Keep rule $i", "old padding ".repeat(112), endpoint.base, endpoint.model, emptyList(), false, true)
        } + Exchange("Most recent", "Plan B", endpoint.base, endpoint.model, emptyList(), false, true)
        revokeAt("正在压缩", "Check memory", past, 0)
    } finally { credentials.loadState(config) }

    val verifier = project.service<ProjectVerification>()
    val search = ProjectSearch(files)
    val path = "app/signup_input.py"
    val source = checkNotNull(search.resolve(path))
    val disk = source.toNioPath()
    val manager = FileDocumentManager.getInstance()
    val doc = readAction { checkNotNull(manager.getDocument(source)) }
    val text = doc.text
    val command = RunCommand("python3", listOf("--version"))
    search.excerpt(source, 1, 100, 3000)
    val moved = checkNotNull(buildProposal(files, search.read, JsonParser.parseString("""
        {"edits":[{"op":"rename","id":"F1","path":"app/new_signup.py"}]}
    """).asJsonObject))
    val executable = Files.isExecutable(disk)
    try {
        check(disk.toFile().setExecutable(true, true))
        var seen = false
        val state = verifier.verify(command, RunSite.COPY, moved) {
            seen = Files.isExecutable(it.directory.resolve("app/new_signup.py")) && !Files.exists(it.directory.resolve(path))
            RunApproval.DENY
        }
        expect(seen && state.state == CheckState.DENIED, "preserve executable permission on rename")
    } finally { check(disk.toFile().setExecutable(executable, true)) }

    suspend fun change(content: String) = withContext(Dispatchers.EDT) {
        WriteCommandAction.runWriteCommandAction(project) { doc.setText(content) }
    }
    val ignore = files.root.resolve("app/.aiignore")
    val saved = if (ignore.exists()) ignore.readText() else null
    try {
        change("# unsaved draft\n$text")
        var prompted = false
        var continued = false
        val stopped = verifier.verify(command, RunSite.CURRENT, confirmSave = { paths ->
            check(path in paths)
            prompted = true
            ignore.writeText(saved.orEmpty() + "\nsignup_input.py\n")
            true
        }) {
            continued = true
            RunApproval.DENY
        }
        expect(prompted && !continued && stopped.exitCode == null && Files.readString(disk) == text &&
            readAction { manager.isDocumentUnsaved(doc) }, "changed exclusion at save confirmation")
    } finally {
        if (saved == null) ignore.deleteIfExists() else ignore.writeText(saved)
        // Consume the external change now so a delayed privacy refresh cannot cancel the next inline test.
        LocalFileSystem.getInstance().findFileByNioFile(ignore)?.refresh(false, false)
        change(text)
        withContext(Dispatchers.EDT) { manager.saveDocument(doc) }
    }
    fastLauncher(report.toPath().parent, report)
    check(results.isEmpty()) { results.joinToString() }
    report.appendText("PASS changed key before summary and follow-up, executable rename, changed exclusion before save\n")
}

private suspend fun fastLauncher(base: Path, report: File) {
    val root = base.resolve("short-launcher").createDirectory()
    val runner = VerificationRunner(base.resolve("short-runs"), timeoutMs = 2000)
    val command = RunCommand("python3", listOf("launcher.py"))
    for (pipes in listOf(", stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL", "")) {
        root.resolve("launcher.py").writeText("""
            import os, subprocess, sys
            assert "CODETWILL_EVAL_KEY" not in os.environ
            child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(4)"]$pipes)
            print(child.pid, flush=True)
        """.trimIndent())
        val result = runner.run(command, RunSite.COPY, { ProjectImage.capture(root) }, { true }) { RunApproval.ONCE }
        check(result.state == CheckState.COMPLETED && result.elapsedMs < 2000) { result }
        val worker = ProcessHandle.of(result.output.trim().toLong()).orElse(null)
        delay(150)
        check(worker?.isAlive != true) { "Worker still running after the approved test launcher returned" }
    }
    val cache = base.resolve("worker-runs")
    processChecks(root, cache, VerificationRunner(cache), RunCommand("python3", listOf("check.py"))) { check(it) }
    report.appendText("PASS IDE process tree cancellation, timeout, revoked grant, output limit and cleanup\n")
    report.appendText("PASS fast launcher exit with open and redirected worker pipes, no live descendants\n")
}
