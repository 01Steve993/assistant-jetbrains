package dev.luke.assistant

import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.util.Processor
import kotlinx.coroutines.*

data class Hit(val file: VirtualFile, val path: String, val line: Int = 1, val excerpt: String = "")
data class Attachment(val file: VirtualFile, val range: IntRange? = null, val version: Long? = null) {
    val label get() = file.name + if (range == null) "" else " · 选区"
}
data class Source(val id: String, val path: String, val target: Target) {
    val ranges = mutableListOf<IntRange>()
}

class ProjectSearch(private val files: ProjectFiles) {
    private val project = files.project
    private var entries: List<VirtualFile>? = null
    val read = linkedMapOf<String, Source>()
    val disclosed = linkedSetOf<String>()

    private suspend fun paths(): List<VirtualFile> {
        entries?.let { return it }
        val result = readAction {
            val matching = mutableListOf<VirtualFile>()
            ProjectFileIndex.getInstance(project).iterateContent { file ->
                if (file.isInLocalFileSystem && !file.isDirectory && !file.fileType.isBinary && file.length <= 800000)
                    matching += file
                matching.size < 40000
            }
            matching
        }
        entries = result
        return result
    }

    private suspend fun indexed(word: String): List<VirtualFile> {
        if (DumbService.isDumb(project) || !word.matches(Regex("""[\p{L}\d_]{2,100}"""))) return emptyList()
        return try {
            readAction {
                val found = linkedSetOf<VirtualFile>()
                PsiSearchHelper.getInstance(project).processAllFilesWithWord(word, GlobalSearchScope.projectScope(project),
                    Processor<PsiFile> { psi -> psi.virtualFile?.let { found.add(it) }; found.size < 80 }, false)
                found.toList()
            }
        } catch (_: IndexNotReadyException) { emptyList() }
    }

    suspend fun search(tool: String, query: String, limit: Int = 12): List<Hit> = withContext(Dispatchers.IO) {
        val byName = tool == "list_files" || tool == "search_files"
        val q = query.trim().removePrefix("./").trimEnd('/').let { if (it == ".") "" else it }
        val matches = mutableListOf<Hit>()
        val candidates = if (byName) paths() else {
            val word = Regex("""[\p{L}\d_]+""").findAll(q).maxByOrNull { it.value.length }?.value.orEmpty()
            (indexed(word) + paths().sortedByDescending { it.name.contains(word, true) }.take(200)).distinct()
        }
        var examined = 0
        for (file in candidates) {
            ensureActive()
            if (!file.isValid) continue
            val path = files.relative(file)
            if (path.any { it.isISOControl() }) continue
            if (byName) {
                if (q.isNotEmpty() && !path.contains(q, true)) continue
                if (files.allowed(file)) matches += Hit(file, path)
            } else {
                if (q.isBlank() || ++examined > 260) break
                val body = files.text(file) ?: continue
                for ((i, line) in body.lineSequence().withIndex()) {
                    val pos = line.indexOf(q, ignoreCase = true)
                    if (pos < 0) continue
                    val declaration = declarationPrefix.containsMatchIn(line.take(pos)) ||
                        (line.trimEnd().endsWith("{") && '(' in line && '.' !in line.take(pos)) ||
                        line.drop(pos + q.length).trimStart().startsWith("=")
                    if (tool == "find_symbol" && !declaration || tool == "find_references" && declaration) continue
                    matches += Hit(file, path, i + 1, line.trim().take(190))
                    if (matches.size >= limit || matches.takeLast(3).count { it.file == file } == 3) break
                }
            }
            if (matches.size >= limit) break
        }
        matches
    }

    suspend fun resolve(name: String): VirtualFile? {
        read[name]?.let { return it.target.file }
        if (name.isBlank() || name.startsWith('/') || name.split('/').any { it == ".." }) return null
        return paths().find { files.relative(it) == name && files.allowed(it) }
    }

    suspend fun excerpt(file: VirtualFile, first: Int, lines: Int, budget: Int, ref: Attachment? = null): String {
        if (!files.allowed(file) || file.length > 800000) throw ServiceProblem("文件已被排除、移动或过大。")
        val path = files.relative(file)
        val src = read.values.find { it.path == path } ?: run {
            val disk = DiskVersion.of(file)
            val target = readAction {
                val doc = FileDocumentManager.getInstance().getDocument(file) ?: throw ServiceProblem("无法读取文本。")
                if (doc.textLength > 200000) throw ServiceProblem("文件过长，请选择更小的文件。")
                Target(file, doc, Snapshot(file.path, doc.modificationStamp, doc.text, 0, doc.textLength), disk, false)
            }
            Source("F" + (read.size + 1), path, target).also { read[it.id] = it }
        }
        val snap = src.target.snap
        val area = ref?.range
        if (area != null && (snap.stamp != ref.version || area.last >= snap.text.length))
            throw ServiceProblem("选区已变更，请重新添加。")
        val start = area?.first ?: snap.text.lineSequence().take(first - 1).sumOf { it.length + 1 }
        if (start > snap.text.length) {
            if (src.ranges.isEmpty()) read.remove(src.id)
            return "$path 超过文件行数"
        }
        val text = if (area != null) snap.text.substring(area)
            else snap.text.substring(start).lineSequence().take(lines).joinToString("\n")
        val piece = Context.window(text, budget)
        val range = start until start + piece.length
        if (range in src.ranges) return "已读取 " + src.id + " " + path
        src.ranges += range
        disclosed += path
        val row = snap.text.take(start).count { it == '\n' } + 1
        return "${src.id} $path L$row-L${row + piece.count { it == '\n' }}" +
            (if (start + piece.length < snap.text.length) "（节选）" else "") + "\n" + piece
    }

    companion object {
        private val declarationPrefix = Regex("""\b(class|object|interface|def|fun|val|var|enum|type|function|public|private|protected|static|void)\s+[^(){};=.]*$""")
    }
}
