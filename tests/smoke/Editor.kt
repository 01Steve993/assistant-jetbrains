package sandbox

import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vfs.LocalFileSystem
import dev.luke.assistant.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import java.io.File
import java.nio.file.Path

suspend fun editorTest(report: File) {
    val root = Path.of(System.getProperty("sandbox.project"))
    val sandbox = Path.of(System.getProperty("idea.config.path")).parent
    check(root == sandbox.resolve("sample") && sandbox == report.toPath().parent)
    prepareSyntheticProfile(report.toPath())
    val nextOnly = System.getenv("NEXT_EDIT_SMOKE") == "1"
    if (nextOnly) nextEditFiles(root)
    com.intellij.ide.trustedProjects.TrustedProjects.setProjectTrusted(root, true)
    val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(root, OpenProjectTask.build()))
    report.appendText("PASS fixture opened\n")
    gradleVerificationTest(report)
    val path = Path.of(System.getProperty("sandbox.source"))
    val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
    val offset = System.getProperty("sandbox.offset").toInt()
    DumbService.getInstance(project).waitForSmartMode()
    if (System.getenv("PREDICTION_REPLAY") == "1") return predictionReplay(project, report)
    if (nextOnly) return nextEditTest(project, root, checkNotNull(file.extension), report)
    var editor = withContext(Dispatchers.EDT) {
        val descriptor = OpenFileDescriptor(project, file, offset)
        checkNotNull(FileEditorManager.getInstance(project).openTextEditor(descriptor, true)).also {
            it.caretModel.moveToOffset(offset)
        }
    }
    DumbService.getInstance(project).waitForSmartMode()
    val fs = ProjectFiles(project, project.policy())
    val text = editor.document.immutableCharSequence.toString()
    check(fs.allowed(file)) { "File outside project content" }
    withTimeout(15000) {
        var attempt = 0
        while (true) {
            DumbService.getInstance(project).waitForSmartMode()
            val hints = fs.hints(file, text.take(offset))
            if (hints.any { it.code.contains("loadUser(") || it.code.contains("load_user(") }) break
            report.appendText("Waiting for index after fallback " + ++attempt + "\n")
            delay(350)
        }
    }
    report.appendText("PASS indexed declaration from unopened file\n")
    val profile = Profile(Backend.COMPATIBLE, System.getProperty("sandbox.endpoint"), "gpt-6.3-astra")
    val provider = InlineProvider()
    val request = withContext(Dispatchers.EDT) {
        val mgr = FileEditorManager.getInstance(project)
        if (mgr.selectedTextEditor !== editor) {
            editor = checkNotNull(mgr.openTextEditor(OpenFileDescriptor(project, file, offset), true))
        }
        editor.caretModel.moveToOffset(offset)
        check(mgr.selectedTextEditor === editor) { "Unexpected active editor: " + mgr.selectedTextEditor?.javaClass +
            " same doc=" + (mgr.selectedTextEditor?.document === editor.document) +
            " selected=" + mgr.selectedEditors.map { it.javaClass.name } + " active=" + editor.javaClass.name }
        @Suppress("DEPRECATION")
        val event = InlineCompletionEvent.DirectCall(editor, editor.caretModel.currentCaret)
        check(!provider.isEnabled(event))
        service<Settings>().loadState(Config(profile, profile, configured = true, enabled = false, dataConsent = true))
        check(!provider.isEnabled(event))
        service<Settings>().loadState(Config(profile, profile, configured = true))
        check(!provider.isEnabled(event))
        service<Settings>().loadState(settings().copy(dataConsent = true))
        check(provider.isEnabled(event))
        report.appendText("PASS inactive until configured and enabled\n")
        checkNotNull(event.toRequest())
    }
    report.appendText("Caret " + readAction { editor.caretModel.offset } + ", request " + request.endOffset + "\n")
    val result = provider.getSuggestion(request).getVariants().single().elements.toList()
    check(result.singleOrNull()?.text == "load()") { project.service<InlineState>().last + " got " + result }
    report.appendText("PASS inline suggestion through real editor and loopback model\n")
    check(provider.getSuggestion(request).getVariants().single().elements.toList().single().text == "load()")
    check("本地复用" in project.service<InlineState>().last)
    report.appendText("PASS repeated inline input reuses the current suggestion without a model call\n")
    val approved = settings()
    if (System.getenv("NATIVE_SMOKE") == "1") return nativeTest(editor, offset, report)
    inlineReuse(provider, request, report)
    inlineStream(editor)
    report.appendText("PASS complete first line is deliverable before the model finishes, no duplicated text\n")
    if (file.extension == "py") {
        val bodyRequest = withContext(Dispatchers.EDT) {
            editor.caretModel.moveToOffset(text.indexOf("repo ="))
            @Suppress("DEPRECATION")
            checkNotNull(InlineCompletionEvent.DirectCall(editor, editor.caretModel.currentCaret).toRequest())
        }
        val original = project.policy()
        try {
            for (smart in listOf(true, false)) {
                project.service<ProjectSettings>().loadState(original.copy(smart = smart))
                val result = provider.getSuggestion(bodyRequest).getVariants().single().elements.toList()
                check(result.singleOrNull()?.text == (if (smart) "present_card(uid)" else "pass"))
            }
        } finally {
            project.service<ProjectSettings>().loadState(original)
            withContext(Dispatchers.EDT) { editor.caretModel.moveToOffset(offset) }
        }
        report.appendText("PASS non-member inline context follows package style and respects opt-out and cache changes\n")
    }
    suspend fun completion(model: String, config: Config = approved): List<String> {
        service<Settings>().loadState(config.copy(fill = profile.copy(model = model)))
        return provider.getSuggestion(request).getVariants().single().elements.toList().map { it.text }
    }
    check(completion("fixed-limit", approved.copy(adaptiveFill = false, fillTokenLimit = 384)) == listOf("load()"))
    check("本地复用" !in project.service<InlineState>().last)
    check(completion("small-limit", approved.copy(fillTokenLimit = 40)) == listOf("load()"))
    check("上限 40" in project.service<InlineState>().last)
    report.appendText("PASS inline requests honor adaptive ceiling and fixed output limit\n")
    check(completion("capped") == listOf("load()")) { "Lost complete line at the output limit" }
    check(completion("capped") == listOf("load()") && "本地复用" !in project.service<InlineState>().last)
    check(completion("capped-line").isEmpty())
    check(completion("interrupted").isEmpty())
    check(completion("filtered").isEmpty())
    report.appendText("PASS only complete lines survive the token limit, no suggestions on disconnect or filtering\n")
    service<Settings>().loadState(approved.copy(dataConsent = false))
    check(provider.getSuggestion(request) == com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestion.Empty)
    val denied = runCatching {
        AssistantTask(project, approved.target(true), false).run("no consent", emptyList(), emptyList(), file, {}, {})
    }
    check(denied.exceptionOrNull() is ServiceProblem && "授权" in denied.exceptionOrNull()?.message.orEmpty())
    service<Settings>().loadState(approved)
    report.appendText("PASS revoked consent blocks direct completion and project chat\n")
    val stale = provider.getSuggestion(request)
    withContext(Dispatchers.EDT) { editor.caretModel.moveToOffset(offset - 1) }
    check(stale.getVariants().single().elements.toList().isEmpty())
    report.appendText("PASS moved caret discarded\n")
    composerTest(project, editor, report)
    withContext(Dispatchers.EDT) { sharedModelDiscovery(report) }
    DumbService.getInstance(project).runInDumbMode("Assistant search fixture") {
        check(DumbService.isDumb(project))
        val search = ProjectSearch(fs)
        check(search.search("list_files", "data").any { it.path == "data/users.py" })
        check(search.search("search_code","UserRepository").any { it.path == "data/users.py" })
        check(search.resolve("data/.env") == null && search.resolve("../outside.py") == null)
        val late = search.search("find_symbol", "lateTarget").map { it.path }
        val definitions = search.search("find_symbol", "dispatchJob").map { it.line }
        val calls = search.search("find_references", "dispatchJob")
        val lines = calls.map { it.line }
        check(late == listOf("app/many/tail.py") && definitions == listOf(7) &&
            lines == (7..13).toList() && calls.all { "dispatchJob" in it.excerpt }) {
            "late=$late definitions=$definitions calls=$lines"
        }
        check(search.search("search_code", "dispatchJob").any { it.line == 2 })
        val many = search.execute(ToolCall("find_references", "notify"))
        check("app/submit.py:2" in many && "app/notify.py:1 " in many && "Partial results" in many)
        report.appendText("PASS indexed fallback after 205 decoys, 7 call lines, zero comment hits and partial result notice\n")
    }
    report.appendText("PASS bounded project search during indexing and private path filtering\n")
    referenceChecks(fs, report)
    retrievalCheck(fs, report)
    mcpTest(project, report)
    val assistant = AssistantTask(project, settings().target(true), true, rates = PriceFields("1", "2", "0.5").rates())
    var rounds = 0
    val limited = assistant.run("Six turns", emptyList(), emptyList(), null,
        { if (it.startsWith("第 ")) rounds++ }, {})
    check(rounds == 6 && !limited.complete && limited.proposal == null)
    val stats = assistant.metrics()
    check(stats.rounds == 6 && stats.toolCalls == 5 && stats.outcome == "round_limit")
    check(stats.inputTokens == 600L && stats.outputTokens == 120L && stats.firstTokenMs!! <= stats.durationMs)
    check(stats.cost!!.compareTo("0.00078".toBigDecimal()) == 0)
    check(stats.costSource == "manual" && stats.currency == "USD" && stats.traces.all { it.charge != null })
    check("entry0" !in stats.otlpJson(true))
    val duplicate = assistant.run("Repeat tool", emptyList(), emptyList(), null, {}, {})
    val twice = assistant.metrics()
    check(!duplicate.complete && twice.rounds == 2 && twice.duplicates == 1 && twice.toolCalls == 1)
    check(twice.outcome == "no_progress" && twice.cost == null && twice.inputTokens == null)
    check(twice.traces.first().usage?.input == 100 && twice.traces.last().usage == null)
    report.appendText("PASS multi-round cost, canonical duplicate stop and partial usage not counted as zero\n")
    val invalid = runCatching { assistant.run("Invalid tool",emptyList(),emptyList(),null,{},{}) }
    check(invalid.exceptionOrNull() is ServiceProblem)
    check(assistant.metrics().rounds == 1 && assistant.metrics().toolCalls == 0 && assistant.metrics().outcome == "invalid_tool")
    report.appendText("PASS search stopped after six rounds and unknown tool was refused\n")
    agentTest(project, fs, report)
    executionSafety(fs, report)
    workflowTest(fs, report)
    val other = root.resolveSibling("alternate")
    if (!other.toFile().isDirectory) mcpEditTest(project, report)
    // Keep the active completion fixture native. Chat assertions share one Python conversation across IDEs.
    val profileEditor = if (file.extension == "py") editor else withContext(Dispatchers.EDT) {
        val profileFile = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(root.resolve("app/profile.py")))
        checkNotNull(FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, profileFile), true))
    }
    chatTest(project, profileEditor, report)
    if (profileEditor !== editor) withContext(Dispatchers.EDT) {
        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file, offset), true)
    }
    multiTest(project, editor, root, report)
    sidebarWorkflow(fs, report)
    fileTest(project, root, report)
    verificationTest(project, root, report)
    val disk = DiskVersion.of(file)
    withContext(Dispatchers.EDT) {
        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project,file),true)
        val doc = editor.document
        editor.selectionModel.removeSelection()
        val snap = Snapshot(file.path, doc.modificationStamp, doc.text, 0, doc.textLength)
        val target = Target(file, doc, snap, disk)
        fun revision() = Proposal(listOf(FileChange(target, file.name, segments(text, "updated\n"))))
        val change = revision()
        check(change.decide(project, true))
        check(doc.text == "updated\n")
        check(!change.decide(project, true) && !revision().decide(project, true))
        report.appendText("PASS single write and stale proposal rejection\n")
        val undo = com.intellij.openapi.command.undo.UndoManager.getInstance(project)
        val current = FileEditorManager.getInstance(project).getSelectedEditor(file)
        check(undo.isUndoAvailable(current))
        undo.undo(current)
        check(doc.text == text)
        report.appendText("PASS undo restored the entire original document\n")
    }
    nativeTest(editor, offset, report)
    sidebarLifecycle(project, report)
    com.intellij.ide.trustedProjects.TrustedProjects.setProjectTrusted(other, true)
    if (other.toFile().isDirectory) {
        val second = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(other, OpenProjectTask.build().withForceOpenInNewFrame(true)))
        check(second !== project && !project.isDisposed)
        val alternative = ProjectFiles(second, second.policy())
        val copy = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(other.resolve(root.relativize(path))))
        check(!fs.allowed(copy) && !alternative.allowed(file))
        suspend fun verifyContext(p: ProjectFiles, f: com.intellij.openapi.vfs.VirtualFile, match: String, excluded: String) {
            withTimeout(15000) {
                while (true) {
                    DumbService.getInstance(p.project).waitForSmartMode()
                    // On startup the platform can start reindexing after waitForSmartMode returns.
                    // A cancelled lookup simulates another keystroke, with the same bounded wait.
                    val hints = try { p.hints(f, text.take(offset)) }
                    catch (_: com.intellij.openapi.progress.ProcessCanceledException) {
                        currentCoroutineContext().ensureActive()
                        delay(350)
                        continue
                    }
                    check(hints.none { excluded in it.code })
                    if (hints.any { match in it.code }) break
                    delay(350)
                }
            }
        }
        verifyContext(fs, file, "user_id", "alternate_id")
        verifyContext(alternative, copy, "alternate_id", "user_id")
        val prior = History(project).load()
        check(History(second).load().isEmpty())
        val entry = Exchange("isolated", "answer", profile.address, profile.model, listOf(), false, true)
        History(second).save(listOf(Conversation(items = mutableListOf(entry))))
        check(History(second).load().single().items.single() == entry && History(project).load() == prior)
        report.appendText("PASS simultaneous projects isolated same-named classes, file access and chat history\n")
        mcpEditTest(project, report, second)
    }
}

private suspend fun sidebarLifecycle(project: com.intellij.openapi.project.Project, report: File) {
    val jobs = project.service<ProjectTasks>().scope.coroutineContext.job
    val before = jobs.children.toSet()
    val config = settings()
    val panels = mutableListOf<java.lang.ref.WeakReference<ChatPanel>>()
    fun heap() = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1 shl 20)
    withContext(Dispatchers.EDT) { service<Settings>().loadState(Config()) }
    val initial = heap()
    try {
        repeat(12) {
            withContext(Dispatchers.EDT) {
                val panel = ChatPanel(project)
                panels += java.lang.ref.WeakReference(panel)
                check(jobs.children.any { it !in before })
                com.intellij.openapi.util.Disposer.dispose(panel)
            }
            withTimeout(4000) { while (jobs.children.any { it !in before }) delay(25) }
        }
        val peak = heap()
        // This measures reachability in an isolated IDE. The heap includes indexing and background services.
        repeat(3) {
            delay(120)
            System.gc()
        }
        val retained = panels.count { it.get() != null }
        report.appendText("PASS 12 sidebar dispose cycles, no residual project jobs · live panels=$retained · heap MiB=$initial/$peak/${heap()}\n")
    } finally {
        withContext(Dispatchers.EDT) { service<Settings>().loadState(config) }
    }
}
