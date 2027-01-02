package sandbox

import com.google.gson.JsonParser
import com.intellij.codeInsight.inline.completion.InlineCompletionRequest
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.sun.net.httpserver.HttpServer
import dev.luke.assistant.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

// Synthetic data only. Hold a specific HTTP response until an actual editor mutation occurs.
internal suspend fun inlineReuse(provider: InlineProvider, request: InlineCompletionRequest, report: File) = supervisorScope {
    val editor = request.editor
    val project = checkNotNull(editor.project)
    val original = settings()
    val policy = project.policy()
    val root = Path.of(checkNotNull(project.basePath))
    val source = checkNotNull(FileDocumentManager.getInstance().getFile(editor.document))
    val name = when (source.extension) {
        "py" -> "order_profile.py"
        "java" -> "OrderProfile.java"
        else -> "OrderProfileViewModel.kt"
    }
    val example = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(root.resolve("app/$name")))
    val document = readAction { checkNotNull(FileDocumentManager.getInstance().getDocument(example)) }
    val body = document.immutableCharSequence.toString()
    val next = AtomicReference<CountDownLatch?>()
    val prompts = CopyOnWriteArrayList<String>()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/v1/completions") { exchange ->
        exchange.use {
            val prompt = JsonParser.parseString(exchange.requestBody.reader().readText()).asJsonObject["prompt"].asString
            val latch = next.getAndSet(null)
            prompts += prompt
            val id = prompts.size
            latch?.await(10, TimeUnit.SECONDS)
            val reply = "data: {\"choices\":[{\"text\":\"load$id()\",\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
            try {
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.write(reply.toByteArray())
            } catch (_: java.io.IOException) { /* expected when the subscriber stops */ }
        }
    }
    server.start()
    val test = original.copy(fill = original.fill.copy(address = "http://127.0.0.1:${server.address.port}/v1"))
    val owner = service<Settings>()
    val attr = CredentialAttributes(test.target(false).keyId, "API key")
    fun credential(value: String?) =
        PasswordSafe.instance.set(attr, value?.let { Credentials("API key", it) }, true)
    suspend fun edit(text: String) = withContext(Dispatchers.EDT) {
        WriteCommandAction.runWriteCommandAction(project) { document.setText(text) }
    }
    suspend fun get() = provider.getSuggestion(request).getVariants().singleOrNull()?.elements?.toList()?.singleOrNull()?.text
    suspend fun suspendResponse(block: suspend (Deferred<String?>) -> Unit): String? {
        val count = prompts.size
        val barrier = CountDownLatch(1)
        next.set(barrier)
        val pending = async { get() }
        try {
            withTimeout(8000) { while (prompts.size == count && !pending.isCompleted) delay(15) }
            check(prompts.size == count + 1) { "Expected a fresh request, got ${project.service<InlineState>().last}" }
            block(pending)
        } finally {
            barrier.countDown()
        }
        return try { pending.await() } catch (_: CancellationException) { currentCoroutineContext().ensureActive(); null }
    }
    val ignore = root.resolve("app/.aiignore")
    val prior = if (Files.exists(ignore)) Files.readString(ignore) else null
    fun restore() {
        if (prior == null) Files.deleteIfExists(ignore) else Files.writeString(ignore, prior)
    }
    try {
        credential("synthetic-one")
        owner.loadState(test)
        lateinit var twin: Deferred<String?>
        val first = suspendResponse {
            twin = async { get() }
            delay(180)
        }
        val duplicate = twin.await()
        check(first == "load1()" && duplicate == first && prompts.size == 1) {
            "Equivalent in-flight requests must share an answer, got $first and $duplicate in ${prompts.size} calls"
        }
        repeat(30) { check(get() == first) }
        check(prompts.size == 1)
        report.appendText("PASS two concurrent suggestions and 30 cache hits made exactly one HTTP request\n")
        val exampleName = if (name.endsWith(".py")) "present_card" else "presentCard"
        check(exampleName in prompts.single())
        val replacement = body.replace(exampleName, "renderUpdatedCard")
        edit(replacement)
        check(get() == "load2()" && "renderUpdatedCard" in prompts.last())
        Files.writeString(ignore, prior.orEmpty() + "\n$name\n")
        check(get() == "load3()" && "renderUpdatedCard" !in prompts.last())
        restore()
        edit(body)
        check(get() == "load4()" && exampleName in prompts.last())
        credential("synthetic-two")
        check(get() == "load5()")
        report.appendText("PASS unsaved peer, disk-only exclusion, restored style and credential invalidation\n")
        owner.loadState(test.copy(fillTokenLimit = 34))
        check(suspendResponse { firstJob ->
            twin = async { get() }
            delay(180)
            firstJob.cancel()
        } == null)
        check(twin.await() == "load6()" && prompts.size == 6)
        report.appendText("PASS cancelling one of two equivalent consumers retains one request and delivers to the survivor\n")
        val disk = example.toNioPath()
        val savedAt = Files.getLastModifiedTime(disk)
        val before = Files.readAllBytes(disk)
        try {
            Files.writeString(disk, replacement + "\n")
            val late = get()
            check(late == null || exampleName !in prompts.last()) { "The previous peer content was sent after an external write" }
            val piece = runCatching { ProjectSearch(ProjectFiles(project, policy)).excerpt(example, 1, 100, 600) }
            check(piece.exceptionOrNull() is ServiceProblem || "renderUpdatedCard" in piece.getOrThrow())
        } finally {
            Files.write(disk, before)
            Files.setLastModifiedTime(disk, savedAt)
            example.refresh(false, false)
        }
        report.appendText("PASS external disk change cannot prime the cache from stale IDE text\n")
        owner.loadState(test.copy(fillTokenLimit = 33))
        val originalText = editor.document.immutableCharSequence.toString()
        check(suspendResponse {
            withContext(Dispatchers.EDT) {
                val handle = FileEditorManager.getInstance(project).getSelectedEditor(source)
                WriteCommandAction.runWriteCommandAction(project) {
                    editor.document.insertString(request.endOffset, "pastedText()")
                }
                val undo = com.intellij.openapi.command.undo.UndoManager.getInstance(project)
                check(undo.isUndoAvailable(handle))
                undo.undo(handle)
                check(editor.document.immutableCharSequence.toString() == originalText)
                editor.caretModel.moveToOffset(request.endOffset)
            }
        } == null)
        report.appendText("PASS paste followed by native undo invalidates an in-flight suggestion even when text and caret match again\n")
        check(suspendResponse { edit(replacement) } == null)
        edit(body)
        check(suspendResponse { credential("synthetic-three") } == null)
        check(suspendResponse { Files.writeString(ignore, prior.orEmpty() + "\n$name\n") } == null)
        restore()
        check(suspendResponse { project.service<ProjectSettings>().loadState(policy.copy(smart = false)) } == null)
        project.service<ProjectSettings>().loadState(policy)
        check(suspendResponse { owner.loadState(original) } == null)
        owner.loadState(test.copy(adaptiveFill = false))
        check(suspendResponse {
            withContext(Dispatchers.EDT) {
                FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, example), true)
            }
        } == null)
        withContext(Dispatchers.EDT) {
            FileEditorManager.getInstance(project).closeFile(example)
            FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, source, request.endOffset), true)
        }
        check(suspendResponse {
            withContext(Dispatchers.EDT) { editor.caretModel.moveToOffset(request.endOffset - 1) }
        } == null)
        report.appendText("PASS in-flight peer, credential, privacy, policy, service, selected editor and caret changes dropped stale suggestions\n")
    } finally {
        server.stop(0)
        credential(null)
        restore()
        LocalFileSystem.getInstance().findFileByNioFile(ignore)?.refresh(false, false)
        if (document.immutableCharSequence.toString() != body) edit(body)
        withContext(Dispatchers.EDT) { editor.caretModel.moveToOffset(request.endOffset) }
        owner.loadState(original)
        project.service<ProjectSettings>().loadState(policy)
    }
}
