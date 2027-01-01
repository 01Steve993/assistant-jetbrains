package dev.luke.assistant

import com.intellij.codeInsight.inline.completion.*
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionGrayTextElement
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSingleSuggestion
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestion
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.*
import javax.swing.JLabel

internal fun inlineShortcuts(): String {
    fun key(action: String) = KeymapUtil.getFirstKeyboardShortcutText(action).ifBlank { "未绑定" }
    return "全部采纳  ${key(IdeActions.ACTION_INSERT_INLINE_COMPLETION)}    " +
        "逐行采纳  ${key(IdeActions.ACTION_INSERT_INLINE_COMPLETION_LINE)}"
}

class InlineProvider : InlineCompletionProvider {
    override val id = InlineCompletionProviderID("dev.luke.assistant")
    override val providerPresentation = object : InlineCompletionProviderPresentation {
        override fun getTooltip(project: Project?) = JLabel("CodeTwill    ${inlineShortcuts()}")
    }

    override fun isEnabled(event: InlineCompletionEvent): Boolean {
        val editor = when (event) {
            is InlineCompletionEvent.DocumentChange -> event.editor
            is InlineCompletionEvent.DirectCall -> event.editor
            is InlineCompletionEvent.ManualCall -> event.editor
            else -> return false
        }
        val project = editor.project ?: return false
        val config = settings()
        return config.canSendCode() && config.enabled && !project.isDisposed && project.policy().enabled &&
            !editor.isViewer && editor.caretModel.caretCount == 1 && !editor.selectionModel.hasSelection() &&
            FileDocumentManager.getInstance().getFile(editor.document)?.extension in setOf("kt", "kts", "java", "py")
    }

    override suspend fun getSuggestion(request: InlineCompletionRequest): InlineCompletionSuggestion {
        val editor = request.editor
        val project = editor.project ?: return InlineCompletionSuggestion.Empty
        val doc = request.document
        val stamp = doc.modificationStamp
        val offset = request.endOffset
        val file = FileDocumentManager.getInstance().getFile(doc) ?: return InlineCompletionSuggestion.Empty
        val path = file.path
        val config = settings()
        if (!config.canSendCode() || !config.enabled) return InlineCompletionSuggestion.Empty
        val policy = project.policy()
        val state = project.service<InlineState>()
        if (config.fillTokenLimit !in Context.fillLimits) {
            state.last = "请在设置中将行内补全 Token 上限设为 1–4096。"
            return InlineCompletionSuggestion.Empty
        }
        val start = System.nanoTime()
        fun ms() = (System.nanoTime() - start) / 1_000_000
        suspend fun current() = withContext(Dispatchers.EDT) {
            val valid = !project.isDisposed && !editor.isDisposed && file.isValid && file.path == path && doc.modificationStamp == stamp &&
                editor.caretModel.offset == offset && editor.caretModel.caretCount == 1 && !editor.selectionModel.hasSelection() &&
                FileEditorManager.getInstance(project).selectedTextEditor === editor &&
                settings() === config && project.policy() === policy
            if (valid) state.track(editor)
            valid
        }
        return InlineCompletionSingleSuggestion.build { _ ->
            try {
                val automatic = request.event is InlineCompletionEvent.DocumentChange
                // Overlap local index work with the end of the pause. Keep 250 ms of quiet before network I/O.
                if (automatic) delay(220)
                if (doc.textLength > 500000 || !current()) return@build
                val endpoint = config.target(false)
                val input = withContext(Dispatchers.IO) {
                    val version = project.service<ProjectChanges>().version.value
                    if (!ProjectFiles(project, policy).allowed(file)) return@withContext null
                    val content = doc.immutableCharSequence.toString()
                    if (offset !in 0..content.length) return@withContext null
                    val key = Keys.read(endpoint)
                    val snapshot = InlineInput(InlineSource.capture(file, content), offset,
                        content.substring(0, offset), content.substring(offset, minOf(offset + 1600, content.length)),
                        endpoint, keyFingerprint(key), config.fillTokenLimit, config.adaptiveFill, policy.copy(), version,
                        ProjectRootModificationTracker.getInstance(project).modificationCount, DumbService.isDumb(project))
                    snapshot to key
                } ?: return@build
                val (snapshot, key) = input
                if (!current() || !snapshot.current(project)) return@build
                suspend fun valid(sources: List<InlineSource>) = withContext(Dispatchers.IO) {
                    if (!snapshot.current(project)) return@withContext false
                    val files = ProjectFiles(project, policy)
                    snapshot.file.valid(files) && sources.all { it.valid(files) } &&
                        keyFingerprint(Keys.read(endpoint)) == snapshot.credential && current() && snapshot.current(project)
                }
                if (request.event !is InlineCompletionEvent.ManualCall) {
                    val hit = state.lookup(editor, snapshot)
                    if (hit != null && valid(hit.sources)) {
                        state.last = "${endpoint.model} · 本地复用 · 0 次模型请求 · ${ms()}ms"
                        emit(InlineCompletionGrayTextElement(checkNotNull(hit.text)))
                        return@build
                    }
                }
                val answer = state.shared(editor, snapshot, ::valid) {
                    val files = ProjectFiles(project, policy)
                    val dependencies = linkedMapOf<String, InlineSource>()
                    suspend fun record(peer: VirtualFile, body: String) {
                        dependencies[peer.path] = InlineSource.capture(peer, body)
                    }
                    val before = snapshot.prefix
                    val hints = files.hints(file, before, ::record)
                    val style = files.packageStyle(file, doc.immutableCharSequence, before.takeLast(1200), record = ::record)
                    val fill = Context.build(before, snapshot.suffix, hints, file.extension == "py",
                        maxTokens = snapshot.limit, adaptive = snapshot.adaptive, style = style)
                    val sources = dependencies.values.toList()
                    if (automatic) delay(250L - ms())
                    if (!valid(sources)) return@shared null
                    val prepared = ms()
                    var first = 0L
                    val response = Client.stream(endpoint, key, fill = fill) { if (first == 0L) first = ms() }
                    val capped = response.finishReason == "length"
                    if (!response.finished && !capped)
                        return@shared InlineAnswer(null, "模型没有正常结束本次补全，已丢弃。", sources, false)
                    val text = Suggestions.clean(response.text, fill.suffix, capped)
                    if (text.isBlank()) {
                        val reason = if (capped) "已到补全上限 ${fill.limit}，没有可用的完整行。" else "本次补全没有可插入的新代码。"
                        return@shared InlineAnswer(null, reason, sources, false)
                    }
                    val status = if (capped) "达到上限，仅保留完整行" else "建议"
                    InlineAnswer(text, "${endpoint.model} · 上限 ${fill.limit} tokens · $status ${ms()}ms · 准备 ${prepared}ms" +
                        " · 首段 ${first}ms · 输入约 ${Context.units(fill.prefix + fill.suffix)} tokens", sources, response.finished && !capped)
                } ?: return@build
                state.last = answer.status
                val text = answer.text ?: return@build
                emit(InlineCompletionGrayTextElement(text))
            } catch (ex: CancellationException) { throw ex }
            catch (ex: ProcessCanceledException) { throw ex }
            catch (ex: Exception) { if (current()) state.last = problem(ex) }
        }
    }
}
