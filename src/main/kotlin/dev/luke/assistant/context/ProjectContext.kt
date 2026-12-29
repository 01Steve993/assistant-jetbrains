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
    fun relative(file: VirtualFile) = root.relativize(file.toNioPath()).toString().replace('\\', '/')
    suspend fun allowed(file: VirtualFile) = policy.enabled && file.isValid && file.isInLocalFileSystem &&
        !file.isDirectory && !file.fileType.isBinary && privacy.allows(file.toNioPath()) &&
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

    suspend fun hints(current: VirtualFile, before: String): List<Hint> {
        if (!policy.smart || DumbService.isDumb(project)) return emptyList()
        val q = LanguageHints.query(before) ?: return emptyList()
        val result = mutableListOf<Hint>()
        try {
            withTimeoutOrNull(350) {
                // Get high-confidence candidates before expensive language resolution. Preserve
                // already collected signatures if resolving references exhausts the time budget.
                val direct = readAction {
                    val scope = GlobalSearchScope.projectScope(project)
                    q.files.flatMap { FilenameIndex.getVirtualFilesByName(it, scope).take(4) }
                        .filter { it != current }.distinct().take(8)
                }
                for (file in direct) {
                    ensureActive()
                    val body = text(file, 96000) ?: continue
                    result += LanguageHints.extract(q, relative(file), body, 80)
                }
                val candidates = readAction {
                    val scope = GlobalSearchScope.projectScope(project)
                    val files = linkedMapOf<VirtualFile, Int>()
                    fun add(file: VirtualFile?, rank: Int) {
                        if (file != null && file != current && file.extension in setOf("java", "kt", "py")) {
                            files[file] = maxOf(files[file] ?: 0, rank)
                        }
                    }
                    val doc = FileDocumentManager.getInstance().getCachedDocument(current)
                    val psi = doc?.let { PsiDocumentManager.getInstance(project).getPsiFile(it) }
                    if (direct.size != 1 && psi != null && q.offset < psi.textLength) {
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
                    files.entries.filter { it.key !in direct }.sortedByDescending { it.value }.take(18 - direct.size)
                }
                for ((file, rank) in candidates) {
                    ensureActive()
                    val body = text(file, 96000) ?: continue
                    result += LanguageHints.extract(q, relative(file), body, rank)
                }
            }
        } catch (_: IndexNotReadyException) { return emptyList() }
        return result
    }
}
