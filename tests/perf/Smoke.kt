package sandbox

import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.codeInsight.inline.completion.InlineCompletionRequest
import com.intellij.codeInsight.inline.completion.TypingEvent
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationStarter
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.sun.net.httpserver.HttpServer
import dev.luke.assistant.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JWindow
import kotlin.system.exitProcess
import kotlin.time.measureTime

// Same probe compiled against the two extracted plugin JARs. Never open an existing user project.
class Smoke : ApplicationStarter {
    override val requiredModality get() = ApplicationStarter.NOT_IN_EDT
    override val isHeadless = false

    override fun main(args: List<String>) {
        val report = File(System.getProperty("sandbox.report"))
        try {
            val root = Path.of(System.getProperty("sandbox.project"))
            val path = Path.of(System.getProperty("sandbox.source"))
            val sandbox = Path.of(System.getProperty("idea.config.path")).parent
            check(root == sandbox.resolve("sample") && sandbox == report.toPath().parent && path.startsWith(root))
            prepareSyntheticProfile(report.toPath())
            report.writeText("IDE ${ApplicationInfo.getInstance().build} · local performance probe\n")
            com.intellij.ide.trustedProjects.TrustedProjects.setProjectTrusted(root, true)
            runBlocking {
                val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(root, OpenProjectTask.build()))
                val source = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))
                val offset = System.getProperty("sandbox.offset").toInt()
                val files = ProjectFiles(project, project.policy())
                val before = path.toFile().readText().take(offset)
                withTimeout(35_000) {
                    while (true) {
                        DumbService.getInstance(project).waitForSmartMode()
                        val hints = files.hints(source, before)
                        if (hints.any { "loadUser(" in it.code || "load_user(" in it.code }) break
                        delay(300)
                    }
                }
                val manager = FileEditorManager.getInstance(project)
                if (System.getenv("SIGNATURE_SMOKE") == "1") {
                    retrievalCheck(files, report, requireAll = false)
                    visibleImpact(project, root, report)
                    return@runBlocking
                }
                suspend fun open() = withContext(Dispatchers.EDT) {
                    checkNotNull(manager.openTextEditor(OpenFileDescriptor(project, source, offset), true))
                }
                val initial = open()
                DumbService.getInstance(project).waitForSmartMode()
                delay(600)
                val editor = withContext(Dispatchers.EDT) {
                    val selected = if (initial == manager.selectedTextEditor) initial else open()
                    check(manager.selectedTextEditor === selected)
                    selected
                }
                inline(project, editor, offset, if (source.extension == "py") "#" else "//", report)
                report.samples("first_line", inlineStream(editor, measure = true))
                transcript(project, report)
                retrievalCheck(files, report, requireAll = false)
            }
            report.appendText("OK\n")
            exitProcess(0)
        } catch (error: Throwable) {
            report.appendText(error.stackTraceToString())
            exitProcess(1)
        }
    }
}

// Store all measurements, not only the aggregate. Values in microseconds, provider status uses ms.
private fun File.samples(name: String, values: List<Long>) {
    File(parentFile, "$name.csv").writeText(values.joinToString("\n", "us\n", "\n"))
    val sorted = values.sorted()
    val p95 = sorted[(95 * sorted.size - 1) / 100]
    appendText("$name n=${sorted.size} median_us=${sorted[(sorted.size - 1) / 2]} p95_us=$p95 max_us=${sorted.last()}\n")
}

private suspend fun inline(project: Project, editor: Editor, offset: Int, comment: String, report: File) = coroutineScope {
    val calls = AtomicInteger()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/v1/completions") { exchange ->
        exchange.use {
            exchange.requestBody.readAllBytes()
            calls.incrementAndGet()
            val reply = "data: {\"choices\":[{\"text\":\"load()\",\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.write(reply.toByteArray())
        }
    }
    server.start()
    val settings = service<Settings>()
    val profile = Profile(Backend.COMPATIBLE, "http://127.0.0.1:${server.address.port}/v1", "synthetic")
    val config = Config(profile, profile, configured = true, dataConsent = true)
    val key = CredentialAttributes(config.target(false).keyId, "API key")
    val state = project.service<InlineState>()
    val provider = InlineProvider()
    val doc = editor.document
    val original = doc.immutableCharSequence.toString()
    check(original[offset - 1] == '.')
    suspend fun typed(i: Int): InlineCompletionRequest = withContext(Dispatchers.EDT) {
        val label = "$comment example $i\n"
        val at = label.length + offset - 1
        WriteCommandAction.runWriteCommandAction(project) {
            doc.setText(label + original.removeRange(offset - 1, offset))
            doc.insertString(at, ".")
            editor.caretModel.moveToOffset(at + 1)
        }
        val event = InlineCompletionEvent.DocumentChange(TypingEvent.OneSymbol('.', at), editor)
        check(provider.isEnabled(event))
        checkNotNull(event.toRequest()).also { check(it.endOffset == at + 1) }
    }
    suspend fun suggestion(request: InlineCompletionRequest) =
        provider.getSuggestion(request).getVariants().singleOrNull()?.elements?.toList()?.singleOrNull()?.text

    try {
        PasswordSafe.instance.set(key, Credentials("API key", "mock"), true)
        settings.loadState(config)
        val prepared = mutableListOf<Long>()
        val elapsed = mutableListOf<Long>()
        val prep = Regex("""准备 (\d+)ms""")
        val source = checkNotNull(FileDocumentManager.getInstance().getFile(doc))
        fun observation() = "file=${source.modificationStamp}, doc=${doc.modificationStamp}, " +
            "roots=${ProjectRootModificationTracker.getInstance(project).modificationCount}, dumb=${DumbService.isDumb(project)}"
        repeat(105) { n ->
            val request = typed(n)
            val initial = observation()
            val time = measureTime {
                if (suggestion(request) != "load()") withContext(Dispatchers.EDT) {
                    val active = FileEditorManager.getInstance(project).selectedTextEditor === editor
                    error("event $n · active=$active · offset=${editor.caretModel.offset}/${request.endOffset} · " +
                        "calls=$calls · $initial -> ${observation()} · ${state.last}")
                }
            }
            val value = checkNotNull(prep.find(state.last)) { state.last }.groupValues[1].toLong()
            check(value >= 249) { "Network quiet period skipped: $value ms" }
            if (n >= 5) {
                prepared.add(value * 1000)
                elapsed.add(time.inWholeMicroseconds)
            } else report.appendText("warmup event=$n prepare_ms=$value\n")
        }
        check(calls.get() == 105) { "Unexpected request count ${calls.get()}" }
        report.samples("typed_prepare", prepared)
        report.samples("typed_total", elapsed)
        val direct = withContext(Dispatchers.EDT) {
            @Suppress("DEPRECATION")
            checkNotNull(InlineCompletionEvent.DirectCall(editor, editor.caretModel.currentCaret).toRequest())
        }
        val warm = List(30) { measureTime { check(suggestion(direct) == "load()") }.inWholeMicroseconds }
        report.samples("reuse", warm)
        check(calls.get() == 105)
        val stale = List(20) { i ->
            val event = typed(105 + i)
            val collector = async(start = CoroutineStart.UNDISPATCHED) { suggestion(event) }
            delay(20)
            collector
        }
        val final = typed(125)
        check(suggestion(final) == "load()")
        val emitted = stale.count {
            try { it.await() != null }
            catch (_: CancellationException) { currentCoroutineContext().ensureActive(); false }
        }
        report.appendText("cache_calls=0 stale_emissions=$emitted cancelled=${stale.count { it.isCancelled }} burst_calls=${calls.get() - 105}\n")
        check(emitted == 0 && calls.get() == 106)
    } finally {
        settings.loadState(Config())
        PasswordSafe.instance.set(key, null, true)
        server.stop(0)
    }
}

private suspend fun transcript(project: Project, report: File) = coroutineScope {
    val source = buildString {
        repeat(40) { i ->
            append("## 第 $i 段 · 张量转换\n\n")
            append("调用 `.numpy()` 会返回一个 **NumPy 数组**。注意设备位置，长文本换行时需要保留当前的阅读位置。\n\n")
            append("> 只在不需要梯度时使用，引用中的行内代码 `tensor` 也要渲染。\n\n")
            append("```python\ndef example_$i(pred):\n    return pred.detach().cpu().numpy()\n```\n\n")
            append("| 条件 | 说明 |\n|---|---|\n| 在 CPU 上 | `.cpu()` |\n| 不保留梯度 | `.detach()` |\n\n")
        }
    }
    val (view, pane, window) = withContext(Dispatchers.EDT) {
        val view = ReplyView(project, emptyList()) { _, _ -> }
        val pane = TranscriptScroll(Stack().apply { row(view.panel) })
        val window = JWindow().apply {
            focusableWindowState = false
            contentPane.add(pane)
            setSize(400, 720)
            isVisible = true
        }
        view.show(parseReply(source.substring(0, 220), streaming = true))
        pane.followAnswer()
        Triple(view, pane, window)
    }
    val wait = mutableListOf<Long>()
    val render = mutableListOf<Long>()
    var anchor = -1
    try {
        delay(180)
        val input = launch(Dispatchers.Default) {
            while (isActive) {
                val at = System.nanoTime()
                withContext(Dispatchers.EDT) { wait.add((System.nanoTime() - at) / 1000) }
                delay(9)
            }
        }
        try {
            val chunks = (250 until source.length step 64).toList() + source.length
            for ((i, end) in chunks.withIndex()) {
                val blocks = withContext(Dispatchers.Default) { parseReply(source.substring(0, end), streaming = end != source.length) }
                withContext(Dispatchers.EDT) {
                    val bar = pane.verticalScrollBar
                    if (i == 35) {
                        check(pane.following && bar.value > 200)
                        bar.value -= 160
                        anchor = bar.value
                        check(!pane.following)
                    }
                    if (i in 36..65) check(bar.value == anchor && !pane.following) { "Reading position changed: $anchor -> ${bar.value}" }
                    if (i in 66..85) bar.value -= 16
                    if (i == 86) pane.followAnswer()
                    render.add(measureTime {
                        view.show(blocks)
                        window.validate()
                        pane.paintImmediately(0, 0, pane.width, pane.height)
                    }.inWholeMicroseconds)
                }
                delay(26)
            }
            delay(100)
            withContext(Dispatchers.EDT) {
                val bar = pane.verticalScrollBar
                check(pane.following && bar.value == bar.maximum - bar.visibleAmount && anchor > 0)
            }
        } finally {
            input.cancelAndJoin()
        }
        report.samples("reply_render", render)
        report.samples("event_wait", wait)
        report.appendText("reply_chars=${source.length} paused_at=$anchor followed_again=true\n")
    } finally {
        withContext(Dispatchers.EDT + NonCancellable) { window.dispose() }
    }
}
