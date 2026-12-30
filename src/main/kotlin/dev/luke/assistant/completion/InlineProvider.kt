package dev.luke.assistant

import com.intellij.codeInsight.inline.completion.*
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionGrayTextElement
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSingleSuggestion
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestion
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap

@Service(Service.Level.PROJECT)
class InlineState {
    val active = ConcurrentHashMap<Editor, Job>()
    @Volatile var last = "尚未收到补全请求"
}

class InlineProvider : InlineCompletionProvider {
    override val id = InlineCompletionProviderID("dev.luke.assistant")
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
            !project.isDisposed && !editor.isDisposed && file.isValid && file.path == path && doc.modificationStamp == stamp &&
                editor.caretModel.offset == offset && !editor.selectionModel.hasSelection() &&
                FileEditorManager.getInstance(project).selectedTextEditor === editor &&
                settings() === config && project.policy() === policy
        }
        return InlineCompletionSingleSuggestion.build { _ ->
            val job = currentCoroutineContext().job
            state.active.put(editor, job)?.takeIf { it !== job }?.cancel()
            try {
                if (request.event is InlineCompletionEvent.DocumentChange) delay(250)
                if (!current() || doc.textLength > 500000) return@build
                val fill = withContext(Dispatchers.IO) {
                    val files = ProjectFiles(project, policy)
                    if (!files.allowed(file)) return@withContext null
                    val text = doc.immutableCharSequence
                    if (offset !in 0..text.length) return@withContext null
                    val before = text.subSequence(0, offset).toString()
                    val hints = files.hints(file, before)
                    Context.build(before, text.subSequence(offset, minOf(offset + 1600, text.length)).toString(),
                        hints, file.extension == "py", maxTokens = config.fillTokenLimit, adaptive = config.adaptiveFill)
                } ?: return@build
                val endpoint = config.target(false)
                val key = Keys.read(endpoint)
                if (!current()) return@build
                val prepared = ms()
                var first = 0L
                val response = Client.stream(endpoint, key, fill = fill) { if (first == 0L) first = ms() }
                if (!current() || state.active[editor] !== job) return@build
                val capped = response.finishReason == "length"
                if (!response.finished && !capped) {
                    state.last = "模型没有正常结束本次补全，已丢弃。"
                    return@build
                }
                val text = Suggestions.clean(response.text, fill.suffix, capped)
                if (text.isBlank()) {
                    state.last = if (capped) "已到补全上限 ${fill.limit}，没有可用的完整行。" else "本次补全没有可插入的新代码。"
                    return@build
                }
                val status = if (capped) "达到上限，仅保留完整行" else "建议"
                state.last = "${endpoint.model} · 上限 ${fill.limit} tokens · $status ${ms()}ms · 准备 ${prepared}ms · 首段 ${first}ms · 输入约 ${Context.units(fill.prefix + fill.suffix)} tokens"
                emit(InlineCompletionGrayTextElement(text))
            } catch (ex: CancellationException) { throw ex }
            catch (ex: ProcessCanceledException) { throw ex }
            catch (ex: Exception) { state.last = problem(ex) }
            finally { state.active.remove(editor, job) }
        }
    }
}
