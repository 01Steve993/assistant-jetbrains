package dev.luke.assistant

import com.google.gson.JsonObject
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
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
data class Attachment(val file: VirtualFile, val range: IntRange? = null, val version: Long? = null,
                      val lines: IntRange? = null) {
    val suffix get() = lines?.let { if (it.first == it.last) "#${it.first}" else "#${it.first}-${it.last}" }.orEmpty()
    val label get() = file.name + suffix

    companion object {
        fun selection(file: VirtualFile, doc: Document, start: Int, end: Int): Attachment {
            val first = doc.getLineNumber(start) + 1
            val last = doc.getLineNumber(end - 1) + 1
            return Attachment(file, start until end, doc.modificationStamp, first..last)
        }
    }
}
data class Source(val id: String, val path: String, val target: Target) {
    val ranges = mutableListOf<IntRange>()
}

data class ToolCall(val name: String, val query: String, val start: Int = 1, val lines: Int = 100) {
    companion object {
        val names = listOf("list_files", "search_files", "search_code", "find_symbol", "find_references", "read_file")

        fun parse(obj: JsonObject): ToolCall {
            fun invalid(): Nothing = throw ServiceProblem("不支持的检索请求。")
            fun field(key: String) = obj.get(key)?.let {
                if (!it.isJsonPrimitive || !it.asJsonPrimitive.isString) invalid()
                it.asString
            }
            fun count(key: String, default: Int, max: Int): Int {
                val value = obj.get(key) ?: return default
                return value.toString().toIntOrNull()?.takeIf { it in 1..max } ?: invalid()
            }
            val name = field("tool")?.takeIf { it in names } ?: invalid()
            val allowed = if (name == "read_file") setOf("tool", "query", "start", "lines") else setOf("tool", "query")
            if (!allowed.containsAll(obj.keySet())) invalid()
            val query = field("query").orEmpty()
            if (query.length > 512 || query.any(Char::isISOControl) || (query.isBlank() && name != "list_files")) invalid()
            if (name == "read_file") return ToolCall(name, query, count("start", 1, 200000), count("lines", 100, 250))
            return ToolCall(name, query.trim())
        }
    }
}

class ProjectSearch(private val files: ProjectFiles) {
    private val project = files.project
    private var entries: List<VirtualFile>? = null
    val read = linkedMapOf<String, Source>()
    val disclosed = linkedSetOf<String>()
    private val inspected = mutableMapOf<String, MutableList<IntRange>>()

    // A path returned by a filename search alone does not establish any source line.
    fun hasUnverifiedCitation(answer: String): Boolean {
        if (':' !in answer || ('`' !in answer && "](" !in answer)) return false
        fun unverified(span: Span): Boolean {
            val target = span.link ?: span.text.takeIf { span.code } ?: return false
            val match = citation.matchEntire(target) ?: return false
            val (path, number) = match.destructured
            val line = number.toIntOrNull() ?: return true
            return inspected[path]?.none { line in it } ?: (path !in disclosed)
        }
        return parseReply(answer).any { block ->
            when (block) {
                is ReplyBlock.Prose -> block.spans.any(::unverified)
                is ReplyBlock.TableRow -> block.cells.any { it.any(::unverified) }
                else -> false
            }
        }
    }

    suspend fun execute(call: ToolCall, focused: VirtualFile? = null): String {
        if (call.name == "read_file") {
            val file = if (call.query == "@current") focused else resolve(call.query)
            return if (file == null) "文件不存在或无权读取" else excerpt(file, call.start, call.lines, 2400)
        }
        val hits = search(call.name, call.query)
        if (hits.isEmpty()) return "无匹配"
        return hits.joinToString("\n") { hit ->
            disclosed += hit.path
            val ranges = inspected.getOrPut(hit.path) { mutableListOf() }
            if (call.name == "list_files" || call.name == "search_files") return@joinToString hit.path
            ranges += hit.line..hit.line
            val kind = if (importLine.containsMatchIn(hit.excerpt)) "[import] " else ""
            "$kind${hit.path}:${hit.line} ${hit.excerpt}"
        }
    }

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

    suspend fun search(tool: String, query: String, limit: Int = 12, partialSymbol: Boolean = false): List<Hit> = withContext(Dispatchers.IO) {
        val byName = tool == "list_files" || tool == "search_files"
        val q = if (byName) query.trim().removePrefix("./").trimEnd('/').let { if (it == ".") "" else it } else query
        val symbolSearch = tool == "find_references" || tool == "find_symbol"
        val symbol = if (symbolSearch && !partialSymbol && q.isNotBlank())
            Regex("""(?<![\p{L}\p{N}_$])${Regex.escape(q)}(?![\p{L}\p{N}_$])""") else null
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
                    val pos = if (symbol != null) symbol.find(line)?.range?.first ?: continue else line.indexOf(q, ignoreCase = true)
                    if (pos < 0) continue
                    if (symbolSearch) {
                        val prefix = line.take(pos)
                        val suffix = line.drop(pos + q.length).trimStart()
                        val declaration = declarationPrefix.containsMatchIn(prefix) ||
                            (line.trimEnd().endsWith("{") && suffix.startsWith('(') && '(' !in prefix && '.' !in prefix) ||
                            (suffix.startsWith('=') && !suffix.startsWith("==") && !suffix.startsWith("=>"))
                        if (declaration != (tool == "find_symbol")) continue
                    }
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
                val manager = FileDocumentManager.getInstance()
                val doc = manager.getDocument(file) ?: throw ServiceProblem("无法读取文本。")
                if (files.savedOnly && manager.isDocumentUnsaved(doc)) throw ServiceProblem("文件有未保存的编辑。")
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
        val last = row + piece.removeSuffix("\n").count { it == '\n' }
        inspected.getOrPut(path) { mutableListOf() } += row..last
        return "${src.id} $path L$row-L$last" +
            (if (start + piece.length < snap.text.length) "（节选）" else "") + "\n" + piece
    }

    companion object {
        private val citation = Regex("""([\p{L}\w./ -]+\.\w+):(\d+)""")
        private val importLine = Regex("""^(?:import\s|from\s+\S+\s+import\s)""")
        private val declarationPrefix = Regex("""\b(class|object|interface|def|fun|val|var|enum|type|function|public|private|protected|static|void)\s+[^(){};=.]*$""")
    }
}
