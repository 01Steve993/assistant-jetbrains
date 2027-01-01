package dev.luke.assistant

import com.intellij.codeInsight.inline.completion.InlineCompletion
import com.intellij.codeInsight.inline.completion.session.InlineCompletionSession
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.*
import java.lang.ref.WeakReference

internal data class InlineSource(
    val file: VirtualFile, val path: String, val disk: DiskVersion, val stamp: Long, val document: Long?
) {
    companion object {
        suspend fun capture(file: VirtualFile, body: String): InlineSource {
            val disk = DiskVersion.capture(file)
            return readAction {
                val doc = FileDocumentManager.getInstance().getCachedDocument(file)
                if (doc != null && !doc.immutableCharSequence.contentEquals(body))
                    throw ServiceProblem("补全上下文已变化。")
                InlineSource(file, file.path, disk, file.modificationStamp, doc?.modificationStamp)
            }
        }
    }

    suspend fun valid(files: ProjectFiles): Boolean {
        if (!file.isValid || path != file.path || stamp != file.modificationStamp ||
            !files.allowed(file) || disk != DiskVersion.of(file)) return false
        return readAction {
            val manager = FileDocumentManager.getInstance()
            val doc = manager.getCachedDocument(file)
            if (document != null) doc?.modificationStamp == document
            else doc == null || !manager.isDocumentUnsaved(doc)
        }
    }
}

internal data class InlineInput(
    val file: InlineSource, val offset: Int, val prefix: String, val suffix: String,
    val endpoint: Endpoint, val credential: List<Byte>, val limit: Int, val adaptive: Boolean,
    val policy: Policy, val revision: Long, val roots: Long, val indexing: Boolean
) {
    fun current(project: Project) = !project.isDisposed && project.policy() == policy &&
        project.service<ProjectChanges>().version.value == revision &&
        ProjectRootModificationTracker.getInstance(project).modificationCount == roots &&
        DumbService.isDumb(project) == indexing
}

internal data class InlineAnswer(
    val text: String?, val status: String, val sources: List<InlineSource>, val reusable: Boolean
)

internal fun invalidateInlineSessions() {
    if (ApplicationManager.getApplication() == null) return
    ProjectManager.getInstanceIfCreated()?.openProjects?.forEach {
        it.getServiceIfCreated(InlineState::class.java)?.invalidateVisible()
    }
}

@Service(Service.Level.PROJECT)
class InlineState(project: Project, private val scope: CoroutineScope) {
    @Volatile var last = "尚未收到补全请求"
    @Volatile private var visible: WeakReference<InlineCompletionSession>? = null

    internal fun track(editor: Editor) {
        val session = InlineCompletionSession.getOrNull(editor) ?: return
        if (session.provider is InlineProvider) visible = WeakReference(session)
    }

    internal fun invalidateVisible(changed: Document? = null) {
        val session = visible?.get() ?: return
        val editor = session.editor
        // The platform handles typing and partial acceptance in the completion document.
        if (editor.document === changed) return
        fun dismiss() {
            if (!editor.isDisposed && InlineCompletionSession.getOrNull(editor) === session)
                InlineCompletion.getHandlerOrNull(editor)?.cancel()
            if (visible?.get() === session) visible = null
        }
        if (ApplicationManager.getApplication().isDispatchThread) dismiss()
        else scope.launch(Dispatchers.EDT) { dismiss() }
    }

    private data class Entry(val editor: WeakReference<Editor>, val input: InlineInput, val value: InlineAnswer, val at: Long)
    @Volatile private var recent: Entry? = null
    private var expiry: Job? = null
    private class Work(val input: InlineInput, val request: Deferred<InlineAnswer?>, var subscribers: Int = 0)
    private val pending = mutableMapOf<Editor, Work>()

    init {
        val versions = project.service<ProjectChanges>().version
        scope.launch {
            versions.collect {
                val stale = synchronized(pending) {
                    val version = versions.value
                    if (recent?.input?.revision != version) {
                        recent = null
                        expiry?.cancel()
                        expiry = null
                    }
                    pending.values.filter { it.input.revision < version }
                }
                stale.forEach { it.request.cancel() }
            }
        }
    }

    internal fun lookup(editor: Editor, input: InlineInput): InlineAnswer? = recent?.takeIf {
        System.nanoTime() - it.at < 60_000_000_000L && it.editor.get() === editor && it.input == input
    }?.value

    private fun remember(editor: Editor, input: InlineInput, answer: InlineAnswer) {
        if (recent?.value === answer) return
        val at = System.nanoTime()
        recent = Entry(WeakReference(editor), input, answer, at)
        expiry?.cancel()
        expiry = scope.launch {
            delay(60_000)
            synchronized(pending) {
                if (recent?.at == at) {
                    recent = null
                    expiry = null
                }
            }
        }
    }

    // A variant's collector can disappear while the IDE is still requesting an equivalent variant.
    internal suspend fun shared(editor: Editor, input: InlineInput, valid: suspend (List<InlineSource>) -> Boolean,
                                run: suspend () -> InlineAnswer?): InlineAnswer? {
        val work = synchronized(pending) {
            val current = pending[editor]
            val selected = if (current != null && current.input == input && !current.request.isCancelled) current
            else {
                current?.request?.cancel()
                Work(input, scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) { run() }).also { pending[editor] = it }
            }
            selected.subscribers++
            selected
        }
        try {
            val answer = work.request.await() ?: return null
            if (!valid(answer.sources)) return null
            currentCoroutineContext().ensureActive()
            synchronized(pending) {
                if (pending[editor] !== work || work.request.isCancelled) return null
                if (answer.reusable) remember(editor, input, answer)
            }
            return answer
        } catch (ex: CancellationException) {
            currentCoroutineContext().ensureActive()
            return null
        } finally {
            synchronized(pending) {
                if (--work.subscribers == 0) {
                    pending.remove(editor, work)
                    work.request.cancel()
                }
            }
        }
    }
}
