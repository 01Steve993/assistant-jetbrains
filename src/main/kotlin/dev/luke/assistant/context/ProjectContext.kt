package dev.luke.assistant

import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.util.Processor
import kotlinx.coroutines.*
import java.nio.file.Path

class ProjectFiles(val project: Project, val policy: Policy, val savedOnly: Boolean = false) {
    val root = Path.of(project.basePath ?: throw ServiceProblem("请先打开本地项目。"))
    private val privacy = Privacy(root, policy.exclusions)
    fun relative(file: VirtualFile) = root.relativize(file.toNioPath()).joinToString("/")
    suspend fun allowed(file: VirtualFile) = !file.name.equals("AGENTS.md", ignoreCase = true) &&
        inProject(file) && !file.fileType.isBinary

    internal suspend fun inProject(file: VirtualFile) = policy.enabled && file.isValid && file.isInLocalFileSystem &&
        !file.isDirectory && privacy.allows(file.toNioPath()) &&
        readAction { !project.isDisposed && ProjectFileIndex.getInstance(project).isInContent(file) &&
            (!savedOnly || !FileDocumentManager.getInstance().isFileModified(file)) }

    suspend fun canAttach(file: VirtualFile): Boolean {
        if (!allowed(file) || file.length > 800000) return false
        return readAction {
            val doc = FileDocumentManager.getInstance().getCachedDocument(file)
            doc != null && doc.textLength <= 200000
        }
    }

    suspend fun text(file: VirtualFile, limit: Int = 180000): String? {
        if (!allowed(file) || file.length > limit * 4L) return null
        val cached = readAction {
            val manager = FileDocumentManager.getInstance()
            manager.getCachedDocument(file)?.takeUnless { savedOnly && manager.isDocumentUnsaved(it) }?.immutableCharSequence
        }
        if (cached != null) return if (cached.length > limit) null else cached.toString()
        return try {
            String(file.contentsToByteArray(), file.charset).replace("\r\n", "\n").takeIf { it.length <= limit }
        } catch (_: java.io.IOException) { null }
    }

    suspend fun packageStyle(current: VirtualFile, source: CharSequence, focus: String,
                             skip: Set<String> = emptySet(),
                             record: (suspend (VirtualFile, String) -> Unit)? = null): StyleExample? {
        val ext = current.extension ?: return null
        if (!policy.smart || ext !in setOf("py", "java", "kt", "kts") || !allowed(current)) return null
        val style = PackageStyle(current.nameWithoutExtension, ext, source, focus)
        var best: StyleExample? = null
        var selected: Pair<VirtualFile, String>? = null
        var score = -1
        fun candidate(file: VirtualFile) = file != current && !file.isDirectory && file.extension == ext &&
            file.isInLocalFileSystem && file.length <= 192000 && relative(file) !in skip
        suspend fun consider(candidates: List<VirtualFile>) {
            val ranked = candidates.sortedWith(compareByDescending<VirtualFile> {
                style.affinity(it.nameWithoutExtension)
            }.thenBy { it.path })
            for (file in ranked.take(8)) {
                currentCoroutineContext().ensureActive()
                val path = relative(file)
                if (path.any(Char::isISOControl)) continue
                val body = text(file, 48000) ?: continue
                val (rank, code) = style.example(file.nameWithoutExtension, body) ?: continue
                if (rank > score) {
                    best = StyleExample(path, code)
                    if (record != null) selected = file to body
                    score = rank
                }
            }
        }
        withTimeoutOrNull(120) {
            val peers = readAction { current.parent?.children.orEmpty().filter(::candidate) }
            consider(peers)
            // Kotlin and Java packages can span several directories in one module.
            if (style.packageName.isEmpty() || score >= 5 || DumbService.isDumb(project)) return@withTimeoutOrNull
            val others = try {
                readAction {
                    val index = ProjectFileIndex.getInstance(project)
                    val module = index.getModuleForFile(current) ?: return@readAction emptyList()
                    val scope = GlobalSearchScope.moduleScope(module)
                    val found = mutableListOf<VirtualFile>()
                    var visited = 0
                    PsiSearchHelper.getInstance(project).processAllFilesWithWord(
                        style.packageName.substringAfterLast('.'), scope, Processor<PsiFile> { psi ->
                            val file = psi.virtualFile
                            if (file != null && file.parent != current.parent && candidate(file) &&
                                index.isInTestSourceContent(file) == index.isInTestSourceContent(current)) found += file
                            ++visited < 64
                        }, true)
                    found
                }
            } catch (_: IndexNotReadyException) { emptyList() }
            consider(others)
        }
        selected?.let { (file, body) -> record?.invoke(file, body) }
        return best
    }

    suspend fun hints(current: VirtualFile, before: String,
                      record: (suspend (VirtualFile, String) -> Unit)? = null): List<Hint> {
        if (!policy.smart || DumbService.isDumb(project)) return emptyList()
        val q = LanguageHints.query(before) ?: return emptyList()
        val ranking = LocalRanking(relative(current), before, q.type)
        val result = mutableListOf<Hint>()
        suspend fun extract(file: VirtualFile, rank: Int) {
            val body = text(file, 96000) ?: return
            val path = relative(file)
            val found = LanguageHints.extract(q, path, body, rank)
            if (found.isNotEmpty()) {
                record?.invoke(file, body)
                val score = ranking.score(path, codeOnly(body, file.extension))
                found.mapTo(result) { it.copy(score = it.score + score) }
            }
        }
        try {
            withTimeoutOrNull(350) {
                // Get high-confidence candidates before expensive language resolution. Preserve
                // already collected signatures if resolving references exhausts the time budget.
                val direct = readAction {
                    val scope = GlobalSearchScope.projectScope(project)
                    q.files.flatMap { name ->
                        FilenameIndex.getVirtualFilesByName(name, scope).take(80)
                            .sortedByDescending { ranking.pathScore(relative(it)) }.take(4)
                    }
                        .filter { it != current }.distinct().take(8)
                }
                for (file in direct) {
                    ensureActive()
                    extract(file, 80)
                }
                val candidates = readAction {
                    val scope = GlobalSearchScope.projectScope(project)
                    val files = linkedMapOf<VirtualFile, Int>()
                    fun add(file: VirtualFile?, rank: Int) {
                        if (file != null && file != current && file.extension in setOf("java", "kt", "py")) {
                            files[file] = maxOf(files[file] ?: 0, rank)
                        }
                    }
                    // A locally typed receiver usually resolves to its variable in the current file.
                    // Keep the time for peer usages when a direct candidate already supplied signatures.
                    val needReceiver = direct.size != 1 && (q.type == q.receiver || result.none { !it.isExample })
                    val doc = if (needReceiver) FileDocumentManager.getInstance().getCachedDocument(current) else null
                    val psi = doc?.let { PsiDocumentManager.getInstance(project).getPsiFile(it) }
                    if (psi != null && q.offset < psi.textLength) {
                        var element: PsiElement? = psi.findElementAt(q.offset)
                        repeat(3) {
                            val resolved = element?.reference?.resolve()
                            add(resolved?.containingFile?.virtualFile, 100)
                            element = element?.parent
                        }
                    }
                    // The direct matches above do not need to be loaded again.
                    FileEditorManager.getInstance(project).openFiles.takeLast(10).forEach { add(it, 45) }
                    for (word in listOf(q.type, q.receiver).distinct().filter { it.length >= 3 }) {
                        var count = 0
                        PsiSearchHelper.getInstance(project).processAllFilesWithWord(word, scope, Processor<PsiFile> {
                            add(it.virtualFile, 30)
                            ++count < 10
                        }, true)
                    }
                    files.entries.filter { it.key !in direct }
                        .sortedByDescending { it.value + ranking.pathScore(relative(it.key)) }.take(18 - direct.size)
                }
                for ((file, rank) in candidates) {
                    ensureActive()
                    extract(file, rank)
                }
            }
        } catch (_: IndexNotReadyException) { return emptyList() }
        return result
    }
}
