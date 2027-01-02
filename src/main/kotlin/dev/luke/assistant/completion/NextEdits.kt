package dev.luke.assistant

import com.intellij.codeInsight.inline.completion.session.InlineCompletionSession
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.*
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.psi.*
import kotlinx.coroutines.*
import java.awt.KeyboardFocusManager
import java.beans.PropertyChangeListener
import javax.swing.JFrame

internal class NextEditStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (project.basePath != null) withContext(Dispatchers.EDT) { project.service<NextEdits>().start() }
    }
}

@Service(Service.Level.PROJECT)
internal class NextEdits(private val project: Project, private val scope: CoroutineScope) : Disposable {
    private val manager get() = FileEditorManager.getInstance(project)
    private val revision get() = project.service<ProjectChanges>().version.value
    private val roots get() = ProjectRootModificationTracker.getInstance(project).modificationCount
    private val recent = ArrayDeque<VirtualFile>()
    private val dismissed = linkedSetOf<List<Byte>>()
    private val attempted = linkedSetOf<List<Byte>>()
    private data class Before(
        val editor: Editor, val file: VirtualFile, val original: CharSequence, val stamp: Long, val offset: Int,
        val header: CallableHeader? = null, val evidence: ReferenceResult? = null,
        val pointer: SmartPsiElementPointer<PsiNameIdentifierOwner>? = null, val version: Long, val roots: Long,
        val following: NextEditPlan? = null, var changes: Int = 0
    )
    private var warmed: Before? = null
    private var editing: Before? = null
    private var prepare: Job? = null
    private var settle: Job? = null
    @Volatile private var prediction: Job? = null
    private var strip: NextEditStrip? = null
    private var plan: NextEditPlan? = null
    private var review: ReviewFile? = null
    private var navigation = false
    private var liveEditor: Editor? = null

    fun start() {
        if (!ApplicationManager.getApplication().isHeadlessEnvironment) {
            val keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            val focus = PropertyChangeListener { event ->
                val frame = event.newValue as? JFrame ?: return@PropertyChangeListener
                if (project.isDisposed) return@PropertyChangeListener
                val windows = WindowManager.getInstance()
                if (ProjectManager.getInstance().openProjects.any { it !== project && windows.getFrame(it) === frame }) {
                    clear()
                    project.getServiceIfCreated(InlineState::class.java)?.invalidateVisible()
                }
            }
            keyboard.addPropertyChangeListener("activeWindow", focus)
            Disposer.register(this) { keyboard.removePropertyChangeListener("activeWindow", focus) }
        }
        val events = EditorFactory.getInstance().eventMulticaster
        val versions = project.service<ProjectChanges>().version
        events.addCaretListener(object : CaretListener {
            override fun caretPositionChanged(event: CaretEvent) {
                if (event.editor !== liveEditor || editing != null || navigation) return
                plan?.let {
                    val header = it.signature.after
                    if (it.origin.document !== event.editor.document || event.editor.caretModel.offset in header.start..header.end) return
                    clearVisible()
                }
                warm(event.editor)
            }
        }, this)
        events.addDocumentListener(object : DocumentListener {
            override fun beforeDocumentChange(event: DocumentEvent) {
                val editor = liveEditor ?: return
                if (editor.document !== event.document || !ApplicationManager.getApplication().isDispatchThread) return
                before(editor, event)
            }
            override fun documentChanged(event: DocumentEvent) {
                val initial = editing ?: return
                if (event.document === initial.editor.document && ApplicationManager.getApplication().isDispatchThread)
                    changed(initial)
            }
        }, this)
        project.messageBus.connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) {
                if (!navigation) select((event.newEditor as? TextEditor)?.editor)
            }
        })
        scope.launch(Dispatchers.EDT) {
            versions.collect {
                if (plan?.let { it.revision != versions.value } == true) clearVisible()
            }
        }
        select(manager.selectedTextEditor)
    }

    private fun select(editor: Editor?) {
        if (liveEditor === editor) return
        clear()
        liveEditor = editor
        if (editor == null || editor.project !== project || editor.isViewer) return
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        recent.remove(file)
        recent.addFirst(file)
        if (recent.size > 8) recent.removeLast()
        warm(editor)
    }

    private fun enabled(editor: Editor): Boolean {
        if (editor.isDisposed || editor.project !== project || editor.isViewer || editor.document.textLength > 200000 ||
            !editor.document.isWritable || project.isDisposed || project.basePath == null || editor.caretModel.caretCount != 1) return false
        val config = settings()
        val policy = project.policy()
        return config.enabled && config.nextEdits && config.canSendCode() && policy.enabled && policy.smart &&
            !DumbService.isDumb(project) && activeProject()
    }

    private fun activeProject() = IdeFocusManager.getGlobalInstance().lastFocusedFrame?.project?.let { it === project } != false

    private fun initial(editor: Editor, offset: Int): Before? {
        if (!enabled(editor)) return null
        val doc = editor.document
        val file = FileDocumentManager.getInstance().getFile(doc) ?: return null
        if (!file.isInLocalFileSystem || file.extension !in setOf("kt", "kts", "py", "java")) return null
        val line = doc.getLineNumber(offset)
        val from = doc.getLineStartOffset(line)
        val to = doc.getLineEndOffset(line)
        val original = doc.immutableCharSequence
        if (to - from > 1024) return null
        // Continuation lines may contain only a parameter. Keep this EDT check bounded.
        if ('(' !in original.subSequence(from, to)) {
            val prior = original.subSequence(maxOf(0, from - 1024), from)
            if (prior.lastIndexOf('(') <= prior.lastIndexOf(')')) return null
        }
        return Before(editor, file, original, doc.modificationStamp, offset, version = revision, roots = roots)
    }

    // A broken call can start resolving to another overload immediately after an edit.
    // Retain the identity and the callers from the last committed, unmodified declaration.
    private fun warm(editor: Editor) {
        val offset = editor.caretModel.offset
        warmed?.let {
            if (it.stamp == editor.document.modificationStamp && it.version == revision && it.roots == roots &&
                it.header?.let { h -> offset in h.start..h.end } == true) return
        }
        prepare?.cancel()
        warmed = null
        val input = initial(editor, offset) ?: return
        prepare = scope.launch(Dispatchers.IO) {
            delay(120)
            try {
                val files = ProjectFiles(project, project.policy().copy())
                if (!files.allowed(input.file)) return@launch
                val header = CallableHeader.at(input.original.toString(), input.file.extension!!, offset) ?: return@launch
                val pointer = readAction {
                    val psi = PsiDocumentManager.getInstance(project).getPsiFile(editor.document) ?: return@readAction null
                    val declaration = generateSequence(psi.findElementAt(header.start)) { it.parent }
                        .filterIsInstance<PsiNameIdentifierOwner>().firstOrNull { it.nameIdentifier?.textOffset == header.start }
                    declaration?.let { SmartPointerManager.createPointer(it) }
                } ?: return@launch
                val evidence = files.referencesAt(input.file, header.start, input.stamp)
                if (evidence.stale || evidence.declaration?.range?.first != header.start) return@launch
                withContext(Dispatchers.EDT) {
                    if (editor === liveEditor && enabled(editor) && editor.document.modificationStamp == input.stamp &&
                        revision == input.version && roots == input.roots && project.policy() == files.policy)
                        warmed = input.copy(header = header, evidence = evidence, pointer = pointer)
                }
            } catch (_: java.io.IOException) { /* A concurrent save discards the old snapshot. */ }
            catch (_: ServiceProblem) { /* Do not infer from incomplete input. */ }
        }
    }

    private fun before(editor: Editor, event: DocumentEvent) {
        settle?.cancel()
        prepare?.cancel()
        prediction?.cancel()
        val following = plan?.takeIf { previous ->
            val site = previous.sites.first()
            previous.current(project) && !previous.limited && site.canPreview &&
                site.site.target.document === event.document && site.site.target.snap.stamp == event.document.modificationStamp &&
                event.offset in site.edit!!.start..site.edit.end
        }
        if (plan != null) clearVisible()
        val undo = UndoManager.getInstance(project)
        if (!enabled(editor) || undo.isUndoInProgress || undo.isRedoInProgress || event.isWholeTextReplaced ||
            event.document.isInBulkUpdate || event.newLength > 1024 || event.oldLength > 1024 ||
            CommandProcessor.getInstance().currentCommandName.orEmpty().startsWith("CodeTwill") ||
            InlineCompletionSession.getOrNull(editor)?.context?.let {
                it.isCurrentlyDisplaying() && event.newLength > 0 && it.textToInsert().startsWith(event.newFragment)
            } == true) {
            editing = null
            warmed = null
            return
        }
        val old = warmed
        warmed = null
        if (editing == null) {
            editing = old?.takeIf {
                it.stamp == event.document.modificationStamp && revision == it.version && roots == it.roots &&
                    it.header?.let { h -> event.offset in h.start..h.end } == true
            } ?: initial(editor, event.offset)?.copy(following = following)
        }
    }

    private fun changed(input: Before) {
        input.changes++
        val editor = input.editor
        val stamp = editor.document.modificationStamp
        val file = input.file
        val order = recent.toList()
        val policy = project.policy().copy()
        val config = settings()
        settle = scope.launch(Dispatchers.IO) {
            try {
                delay(550)
                val version = revision
                val files = ProjectFiles(project, policy)
                if (!files.allowed(file) || input.roots != roots || policy != project.policy()) return@launch
                val text = editor.document.immutableCharSequence.toString()
                if (version != input.version + input.changes || editor.document.modificationStamp != stamp) return@launch
                if (input.following != null) {
                    val target = Target(file, editor.document, Snapshot(file.path, stamp, text, 0, text.length),
                        DiskVersion.capture(file), false)
                    val next = input.following.following(files, target, version) ?: return@launch
                    if (!readAction { next.allowed(project, next.sites.first()) }) return@launch
                    withContext(Dispatchers.EDT) {
                        if (editing === input && editor === liveEditor && enabled(editor) && next.current(project))
                            show(editor, next)
                    }
                    return@launch
                }
                val old = input.original.toString()
                val extension = file.extension ?: return@launch
                val header = input.header ?: CallableHeader.at(old, extension, input.offset) ?: return@launch
                val change = header.change(old, text, extension) ?: return@launch
                val origin = Target(file, editor.document, Snapshot(file.path, stamp, text, 0, text.length),
                    DiskVersion.capture(file), false)
                val found = input.evidence ?: files.referencesAt(file, change.after.start, stamp)
                if (found.stale || found.references.isEmpty()) return@launch
                val trusted = input.evidence != null && !found.ambiguous && readAction {
                    val declaration = input.pointer?.element
                    declaration?.containingFile?.virtualFile == file && declaration.nameIdentifier?.textOffset == header.start &&
                        declaration.name == change.after.name
                }
                val sites = change.candidates(found.references, origin, order, trusted).filter {
                    files.allowed(it.site.target.file) && readAction { it.site.target.valid(project) }
                }
                if (sites.isEmpty()) return@launch
                val next = NextEditPlan(origin, change, sites, version, input.roots, policy, config, !trusted || found.partial)
                val fingerprint = next.fingerprint
                if (!readAction { next.allowed(project, sites.first()) }) return@launch
                withContext(Dispatchers.EDT) {
                    if (editing !== input || editor !== liveEditor || !enabled(editor) || !next.current(project) ||
                        stamp != editor.document.modificationStamp || fingerprint in dismissed) return@withContext
                    show(editor, next)
                    if (!next.limited && sites.first().edit?.options?.isNotEmpty() == true && fingerprint !in attempted)
                        infer(editor, next, fingerprint)
                }
            } catch (_: java.io.IOException) { /* Concurrent VFS edits invalidate this prediction. */ }
            catch (_: ServiceProblem) { /* Only verified targets are actionable. */ }
            finally {
                withContext(NonCancellable + Dispatchers.EDT) {
                    if (editing === input && stamp == editor.document.modificationStamp) editing = null
                }
            }
        }
    }

    private fun infer(editor: Editor, next: NextEditPlan, fingerprint: List<Byte>) {
        prediction = scope.launch(Dispatchers.IO) {
            try {
                val inline = project.service<InlineState>()
                withTimeout(8500) { while (inline.busy(editor)) delay(100) }
                val filled = next.infer(project, editor) {
                    withContext(Dispatchers.EDT) {
                        if (next !== plan || !enabled(editor) || !next.current(project) || inline.busy(editor)) false
                        else attempted.remember(fingerprint)
                    }
                } ?: return@launch
                withContext(Dispatchers.EDT) {
                    if (plan === next && enabled(editor) && next.current(project))
                        show(editor, next.copy(sites = listOf(filled) + next.sites.drop(1)))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: ProcessCanceledException) { throw e }
            catch (e: Exception) {
                if (!project.isDisposed) project.service<InlineState>().last = "下一处仅定位 · " + problem(e)
            }
        }
    }

    private fun MutableSet<List<Byte>>.remember(value: List<Byte>): Boolean {
        if (!add(value)) return false
        if (size > 64) remove(first())
        return true
    }

    private fun show(editor: Editor, next: NextEditPlan) {
        strip?.remove()
        if (review != null && plan?.sites?.first() != next.sites.first()) {
            review?.proposal?.invalidate()
            review = null
        }
        plan = next
        val selected = manager.selectedEditor ?: return
        strip = NextEditStrip(manager, selected, next, ::jump, ::preview) {
            dismissed.remember(next.fingerprint)
            clear()
        }
        liveEditor = editor
    }

    fun available(editor: Editor) = liveEditor === editor && plan?.current(project) == true && enabled(editor)

    suspend fun impact(file: VirtualFile, prompt: String): NextEditPlan? = withContext(Dispatchers.EDT) {
        val next = plan ?: return@withContext null
        if (next.limited || !next.current(project) || !related.containsMatchIn(prompt)) return@withContext null
        next.takeIf { file == it.origin.file || it.sites.any { item -> item.site.target.file == file } }
    }

    companion object {
        private val related = Regex("""(?i)调用|签名|引用|受影响|同步修改|下一个改动|下一处|\b(callers?|references?|impact|signature|usages?|propagate)\b""")
    }

    fun jump(index: Int = 0) {
        val current = plan ?: return
        val choice = current.sites.getOrNull(index) ?: return
        if (!current.allowed(project, choice)) return clear()
        prediction?.cancel()
        navigation = true
        try {
            val site = choice.site
            val editor = manager.openTextEditor(OpenFileDescriptor(project, site.target.file, site.range.first), true) ?: return
            val ordered = listOf(choice) + current.sites.filterNot { it === choice }
            show(editor, current.copy(sites = ordered))
        } finally { navigation = false }
    }

    private fun preview() {
        val current = plan ?: return
        val choice = current.sites.first()
        if (!choice.canPreview || !current.allowed(project, choice)) return clear()
        val diff = review ?: ReviewFile(choice.suggestion {
            plan?.sites?.firstOrNull() === choice && current.allowed(project, choice)
        })
            .also { file ->
                review = file
                file.proposal.listen {
                    if (file.proposal.count == 0) {
                        dismissed.remember(current.fingerprint)
                        clear()
                    }
                }
            }
        navigation = true
        try { manager.openFile(diff, true) } finally { navigation = false }
    }

    fun ordinaryCompletion() { prediction?.cancel() }

    fun invalidate() {
        prediction?.cancel()
        if (ApplicationManager.getApplication().isDispatchThread) clear()
        else scope.launch(Dispatchers.EDT) { clear() }
    }

    private fun clearVisible() {
        prediction?.cancel()
        strip?.remove()
        strip = null
        plan = null
        val old = review
        review = null
        if (old != null && old.proposal.active && old.proposal.count != 0) old.proposal.invalidate()
    }

    private fun clear() {
        clearVisible()
        settle?.cancel()
        prepare?.cancel()
        editing = null
        warmed = null
    }

    override fun dispose() {
        if (ApplicationManager.getApplication().isDispatchThread) clear()
    }
}
