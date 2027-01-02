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

data class Hit(val file: VirtualFile, val path: String, val line: Int = 1, val excerpt: String = "",
               val invocation: Boolean = false, val methodReference: Boolean = false, val unconfirmed: Boolean = false) {
    val location get() = "$path:$line"
}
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

    // Offsets refer to one immutable document snapshot. Never join across an unread character.
    fun takeUnread(range: IntRange): List<IntRange> {
        if (range.isEmpty()) return emptyList()
        val missing = mutableListOf<IntRange>()
        var cursor = range.first
        for (part in ranges) {
            if (part.last < cursor) continue
            if (part.first > range.last) break
            if (cursor < part.first) missing += cursor until part.first
            cursor = part.last + 1
        }
        if (cursor <= range.last) missing += cursor..range.last
        if (missing.isNotEmpty()) {
            val all = (ranges + listOf(range)).sortedBy { it.first }
            ranges.clear()
            for (piece in all) {
                val prev = ranges.lastOrNull()
                if (prev == null || prev.last + 1 < piece.first) ranges += piece
                else ranges[ranges.lastIndex] = prev.first..maxOf(prev.last, piece.last)
            }
        }
        return missing
    }
}

internal class ToolArgumentProblem(val hint: String) : ServiceProblem("不支持的检索请求。")

data class ToolCall(val name: String, val query: String, val start: Int = 1, val lines: Int = 100) {
    companion object {
        val names = listOf("list_files", "search_files", "search_code", "find_symbol", "find_references", "read_file")

        // Model-only spelling repairs. MCP still uses the strict parser directly.
        internal fun fromModel(obj: JsonObject, repairs: MutableList<LocalRepair>? = null): ToolCall {
            val name = obj["tool"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            val spellings = when (name) {
                "read_file" -> listOf("path")
                "list_files" -> listOf("path", "directory")
                "find_symbol", "find_references" -> listOf("identifier")
                else -> return parse(obj)
            }
            val copy = obj.deepCopy()
            val alias = spellings.singleOrNull { copy.has(it) && !copy.has("query") }
            if (alias != null) copy.add("query", copy.remove(alias))
            var numbers = 0
            if (name == "read_file") for (key in listOf("start", "lines")) {
                val value = copy.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString } ?: continue
                if (value.asString.matches(Regex("[0-9]{1,6}"))) {
                    copy.addProperty(key, value.asString.toInt())
                    numbers++
                }
            }
            val call = parse(copy)
            if (name == "read_file" || name == "list_files") {
                val path = if (name == "list_files") call.query.removeSuffix("/") else call.query
                val root = name == "list_files" && call.query in listOf("", ".", "./")
                if (!root && ('\\' in path || ':' in path || path.split('/').any { it in setOf("", ".", "..") }))
                    throw ToolArgumentProblem("Supply a project-relative path without traversal or empty segments.")
                if (call.start + call.lines - 1 > 200000)
                    throw ToolArgumentProblem("The requested range cannot go beyond line 200000.")
            }
            if (alias != null) repairs?.add(LocalRepair.valueOf(alias.uppercase()))
            repeat(numbers) { repairs?.add(LocalRepair.NUMBER) }
            return call
        }

        fun parse(obj: JsonObject): ToolCall {
            fun field(key: String) = obj.get(key)?.let {
                if (!it.isJsonPrimitive || !it.asJsonPrimitive.isString) throw ToolArgumentProblem("$key must be a string.")
                it.asString
            }
            fun count(key: String, default: Int, max: Int): Int {
                val value = obj.get(key) ?: return default
                return value.toString().toIntOrNull()?.takeIf { it in 1..max }
                    ?: throw ToolArgumentProblem("$key must be an integer from 1 to $max.")
            }
            val name = field("tool")?.takeIf { it in names } ?: throw ToolArgumentProblem("Use a supported tool name in tool.")
            val allowed = if (name == "read_file") setOf("tool", "query", "start", "lines") else setOf("tool", "query")
            if (!allowed.containsAll(obj.keySet())) throw ToolArgumentProblem("For $name use only flat fields ${allowed.joinToString()}.")
            val query = field("query").orEmpty()
            if (query.length > 512 || query.any(Char::isISOControl) || (query.isBlank() && name != "list_files"))
                throw ToolArgumentProblem("For $name supply one non-empty query of up to 512 characters without control characters.")
            if (name == "read_file") return ToolCall(name, query, count("start", 1, 200000), count("lines", 100, 250))
            return ToolCall(name, query.trim())
        }
    }
}

class ProjectSearch(private val files: ProjectFiles, prompt: String? = null, private val request: String? = prompt) {
    private data class Results(val hits: List<Hit>, val partial: Boolean, val note: String = "")
    private data class Declaration(val path: String, val offset: Int)
    private val selections = mutableMapOf<String, IntRange>()
    internal val sites = if (prompt != null && files.policy.smart) CallSites.from(prompt) else null
    private val numbered = prompt != null && lineNumbers.containsMatchIn(prompt)
    private val project = files.project
    private var entries: List<VirtualFile>? = null
    val read = linkedMapOf<String, Source>()
    val disclosed = linkedSetOf<String>()
    private val inspected = mutableMapOf<String, MutableList<IntRange>>()
    private val shown = mutableSetOf<Pair<String, String>>()
    private class Excerpt(val path: String, val header: String, val text: String, val row: Int,
                          val source: Source? = null, val range: IntRange? = null, val start: Int = 0) {
        var delivered = -1
    }
    private val excerpts = mutableListOf<Excerpt>()

    // History compaction can cut a block after its header. Do not authorize hidden lines or anchors.
    internal fun markDelivered(context: String) {
        inspected.clear()
        read.values.forEach { it.ranges.clear() }
        for (excerpt in excerpts) {
            val position = context.indexOf(excerpt.header)
            if (position >= 0 && excerpt.delivered < excerpt.text.length) {
                val start = position + excerpt.header.length
                var length = 0
                while (length < excerpt.text.length && start + length < context.length &&
                    excerpt.text[length] == context[start + length]) length++
                excerpt.delivered = maxOf(excerpt.delivered, length)
            }
            if (excerpt.delivered < 0 || excerpt.delivered == 0 && excerpt.text.isNotEmpty()) continue
            val body = excerpt.text.take(excerpt.delivered)
            val end = excerpt.row + body.removeSuffix("\n").count { it == '\n' }
            inspected.getOrPut(excerpt.path) { mutableListOf() } += excerpt.row..end
            val src = excerpt.source ?: continue
            val range = checkNotNull(excerpt.range)
            when {
                range.isEmpty() -> src.ranges += range
                excerpt.delivered == excerpt.text.length -> src.takeUnread(range)
                !numbered -> src.takeUnread(range.first until excerpt.start + excerpt.delivered)
            }
        }
    }
    private var indexUnavailable = false
    private val evidence = mutableMapOf<String, Target>()

    // Search hits and style samples need the same version boundary as editable excerpts.
    internal suspend fun remember(file: VirtualFile, text: String) {
        val path = files.relative(file)
        val previous = evidence[path]
        if (previous != null) {
            if (previous.snap.text != text) changed()
            return
        }
        val disk = DiskVersion.capture(file)
        evidence[path] = readAction {
            val doc = FileDocumentManager.getInstance().getDocument(file) ?: changed()
            if (doc.immutableCharSequence.toString() != text) changed()
            Target(file, doc, Snapshot(file.path, doc.modificationStamp, text, 0, text.length), disk, false)
        }
    }

    private fun changed(): Nothing = throw ServiceProblem("项目文件已变化，请重新检索。")

    internal suspend fun validateEvidence() {
        for ((path, t) in evidence) {
            currentCoroutineContext().ensureActive()
            if (!t.file.isValid || t.file.path != t.snap.file || files.relative(t.file) != path ||
                t.document.modificationStamp != t.snap.stamp || DiskVersion.of(t.file) != t.disk ||
                !files.allowed(t.file)) changed()
        }
    }

    internal val evidencePaths: Set<String> get() = evidence.keys
    internal fun snapshot(path: String): String? = evidence[path]?.snap?.text

    internal suspend fun priorCallers(file: VirtualFile, prompt: String): String? {
        val edits = project.getServiceIfCreated(NextEdits::class.java) ?: return null
        val plan = edits.impact(file, prompt) ?: return null
        val declaration = plan.origin
        if (!files.allowed(declaration.file)) return null
        remember(declaration.file, declaration.snap.text)
        val path = files.relative(declaration.file)
        disclosed += path
        val callers = plan.sites.take(12).map { candidate ->
            if (!readAction { plan.allowed(project, candidate) }) changed()
            val site = candidate.site
            val target = site.target
            remember(target.file, target.snap.text)
            disclosed += site.path
            val header = "[prior reference, verify] ${site.path}:${site.line} "
            val snippet = target.snap.text.lineSequence().elementAt(site.line - 1).trim().take(200)
            excerpts += Excerpt(site.path, header, snippet, site.line)
            header + snippet
        }
        val signature = plan.signature
        return buildString {
            appendLine("IDE prior declaration: $path · ${signature.before.name} → ${signature.after.name}.")
            appendLine("References resolved before the signature changed. Recheck each before editing. Ask for missing business values.")
            append(callers.joinToString("\n"))
            if (callers.size < plan.sites.size) append("\nPartial results. More references were found.")
        }
    }
    internal val hasInspectedLines get() = inspected.isNotEmpty()

    // A path returned by a filename search alone does not establish any source line.
    fun hasUnverifiedCitation(answer: String): Boolean {
        if (':' !in answer && '#' !in answer) return sites?.mismatch(emptyList()) == true
        val cited = mutableListOf<String>()
        fun unverified(span: Span): Boolean {
            val target = span.link ?: span.text
            if (span.link != null && "://" in target) return false
            val exact = if (span.link != null || span.code) citation.matchEntire(target) else null
            val matches = if (exact != null) sequenceOf(exact) else inlineCitation.findAll(target)
            for (match in matches) {
                val (path, first, last) = match.destructured
                val row = first.toIntOrNull() ?: return true
                val end = if (last.isEmpty()) row else last.toIntOrNull() ?: return true
                if (row < 1 || end < row || end > 200000) return true
                val ranges = inspected[path] ?: return true
                var next = row
                for (range in ranges.sortedBy { it.first }) {
                    if (range.first > next) break
                    next = maxOf(next, range.last + 1)
                    if (next > end) break
                }
                if (next <= end) return true
                cited += "$path:$row"
            }
            return false
        }
        return parseReply(answer).any { block ->
            when (block) {
                is ReplyBlock.Prose -> block.spans.any(::unverified)
                is ReplyBlock.TableRow -> block.cells.any { it.any(::unverified) }
                else -> false
            }
        } || sites?.mismatch(cited) == true
    }

    // Preflight the entire model batch without recording any evidence or invoking a tool.
    internal suspend fun invalidRead(calls: List<ToolCall>, focused: VirtualFile?): Int? {
        for ((index, call) in calls.withIndex()) {
            if (call.name != "read_file") continue
            val file = if (call.query == "@current") focused else resolve(call.query)
            if (file == null || !files.allowed(file) || file.length > 800000) return index + 1
            val valid = readAction {
                val doc = FileDocumentManager.getInstance().getDocument(file)
                doc != null && doc.textLength <= 200000 && call.start <= doc.lineCount.coerceAtLeast(1)
            }
            if (!valid) return index + 1
        }
        return null
    }

    suspend fun execute(call: ToolCall, focused: VirtualFile? = null,
                        readNearby: (suspend (Collection<List<Hit>>) -> String?)? = null): String {
        if (call.name == "read_file") {
            val file = if (call.query == "@current") focused else resolve(call.query)
            return if (file == null) "文件不存在或无权读取" else excerpt(file, call.start, call.lines, 2400)
        }
        val (hits, partial, note) = scan(call.name, call.query, 12, false, focused)
        sites?.record(call, hits, partial)
        val notice = when {
            note.isNotEmpty() -> "\n$note"
            indexUnavailable -> "\nPartial results: IDE indexes unavailable. Only locally scanned files are shown."
            partial -> "\nPartial results: search limit reached. Narrow the query before claiming all sites."
            else -> ""
        }
        if (hits.isEmpty() && partial) return notice.trim()
        if (hits.isEmpty()) return "无匹配"
        val byName = call.name == "list_files" || call.name == "search_files"
        if (!byName && readNearby != null && !(partial && call.name == "find_references") &&
            hits.none { hit -> read.values.any { it.path == hit.path } }) {
            val groups = hits.groupBy { it.path }.values
            if (groups.all { it.last().line - it.first().line <= 12 }) readNearby(groups)?.let { return it + notice }
        }
        return hits.joinToString("\n") { hit ->
            disclosed += hit.path
            if (byName) return@joinToString hit.path
            inspected.getOrPut(hit.path) { mutableListOf() } += hit.line..hit.line
            val kind = when {
                call == sites?.anchor -> "[entry] "
                hit.methodReference -> "[method reference] "
                importLine.containsMatchIn(hit.excerpt) -> "[import] "
                sites != null && call.name == "find_references" && !hit.invocation -> "[non-call] "
                else -> ""
            }
            val text = if (shown.add(hit.location to hit.excerpt)) hit.excerpt else "[see earlier line]"
            val certainty = if (hit.unconfirmed) "[text candidate] " else ""
            val header = "$certainty$kind${hit.location} "
            if (text == hit.excerpt) excerpts += Excerpt(hit.path, header, text, hit.line)
            header + text
        } + notice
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
        if (DumbService.isDumb(project)) {
            indexUnavailable = true
            return emptyList()
        }
        if (!word.matches(Regex("""[\p{L}\d_]{2,100}"""))) return emptyList()
        return try {
            readAction {
                val found = linkedSetOf<VirtualFile>()
                PsiSearchHelper.getInstance(project).processAllFilesWithWord(word, GlobalSearchScope.projectScope(project),
                    Processor<PsiFile> { psi -> psi.virtualFile?.let { found.add(it) }; found.size < 80 }, false)
                found.toList()
            }
        } catch (_: IndexNotReadyException) {
            indexUnavailable = true
            emptyList()
        }
    }

    suspend fun search(tool: String, query: String, limit: Int = 12, partialSymbol: Boolean = false): List<Hit> =
        scan(tool, query, limit, partialSymbol).hits

    private suspend fun scan(tool: String, query: String, limit: Int, partialSymbol: Boolean,
                             focused: VirtualFile? = null) = withContext(Dispatchers.IO) {
        indexUnavailable = false
        val byName = tool == "list_files" || tool == "search_files"
        val q = if (byName) query.trim().removePrefix("./").trimEnd('/').let { if (it == ".") "" else it } else query
        val symbolSearch = tool == "find_references" || tool == "find_symbol"
        val scoped = if (symbolSearch && !partialSymbol && ScopedSymbol.dotted.matches(q)) ScopedSymbol(q) else null
        val symbol = when {
            !symbolSearch -> null
            partialSymbol -> Regex(Regex.escape(q), RegexOption.IGNORE_CASE)
            else -> Regex("""(?<![\p{L}\p{N}_$])${Regex.escape(q)}(?![\p{L}\p{N}_$])""")
        }
        val name = scoped?.name ?: q
        val exact = symbolSearch && !partialSymbol && files.policy.smart && identifier.matches(name)
        val references = exact && tool == "find_references"
        val parameters = if (exact) typedParameters(request, name) else null
        val declarations = mutableListOf<Declaration>()
        val anchor = if (focused == null) read.values.singleOrNull()?.target else evidence[files.relative(focused)]
        val ranking = if (!partialSymbol && anchor != null && files.policy.smart && identifier.matches(name))
            LocalRanking(files.relative(anchor.file), anchor.snap.text, name) else null
        val scores = mutableMapOf<String, Int>()
        val followAliases = tool == "find_references" && !partialSymbol && identifier.matches(q)
        val extensions = mutableSetOf<String>()
        val receiverCalls = mutableMapOf<Hit, String>()
        val groups = mutableListOf<List<Hit>>()
        val candidates = if (byName) paths() else {
            val word = Regex("""[\p{L}\d_]+""").findAll(q).maxByOrNull { it.value.length }?.value.orEmpty()
            val indexed = indexed(word)
            val prioritized = if (ranking == null) indexed else indexed.sortedByDescending { ranking.pathScore(files.relative(it)) }
            val anchors = if (references) selections.keys.mapNotNull { evidence[it]?.file } +
                listOfNotNull(focused?.takeIf { parameters != null }) else emptyList()
            (anchors + prioritized + paths().sortedByDescending { it.name.contains(word, true) }).distinct()
        }
        val fileLimit = if (partialSymbol) 260 else 1024
        var examined = 0
        var remaining = if (partialSymbol) 1_000_000 else 6_000_000
        var partial = entries?.size == 40000 || indexUnavailable
        for (file in candidates) {
            ensureActive()
            if (!file.isValid) continue
            val path = files.relative(file)
            if (path.any { it.isISOControl() }) continue
            if (byName) {
                if (q.isNotEmpty() && !path.contains(q, true)) continue
                if (files.allowed(file)) groups += listOf(Hit(file, path))
            } else {
                if (q.isBlank()) break
                if (examined >= fileLimit || remaining <= 0) {
                    partial = true
                    break
                }
                val body = files.text(file) ?: continue
                examined++
                remaining -= body.length
                if (!body.contains(scoped?.name ?: q, ignoreCase = symbol == null || partialSymbol)) continue
                val code = if (symbol == null) body else codeOnly(body, file.extension)
                // Kotlin extensions can be invoked through an alias after a receiver or safe call.
                val aliases = if (tool == "find_references" && (followAliases || scoped != null) &&
                    (file.extension == "kt" || file.extension == "kts")) {
                    ScopedSymbol.extensionOwner(code, scoped?.name ?: q)?.let {
                        remember(file, body)
                        extensions += it
                    }
                    ScopedSymbol.receiverAliases(code, q)
                } else emptyList()
                val local = when {
                    scoped != null -> scoped.pattern(path, code, tool == "find_symbol") ?: continue
                    symbol != null && followAliases && file.extension in aliasLanguages && "import" in code ->
                        withAliases(symbol, q, code)
                    else -> symbol
                }
                val possibleDeclaration = references && (scoped == null || scoped.pattern(path, code, true) != null)
                val initialCount = declarations.size
                val original = body.lineSequence().iterator()
                var offset = 0
                var pending = 0
                val matches = mutableListOf<Hit>()
                for ((i, line) in code.lineSequence().withIndex()) {
                    val raw = original.next()
                    val startOffset = offset
                    offset += raw.length + 1
                    var invocation = false
                    var methodReference = false
                    var pos = if (local == null) line.indexOf(q, ignoreCase = true) else -1
                    if (local != null) for (match in local.findAll(line)) {
                        val declaration = isDeclaration(line, match.range, file.extension)
                        if (declaration && parameters != null && !matchesParameters(code, startOffset + match.range.last + 1, parameters)) continue
                        if (possibleDeclaration && declaration && match.value == name && declarations.size < 25)
                            declarations += Declaration(path, startOffset + match.range.first)
                        if (declaration != (tool == "find_symbol")) continue
                        if (pos < 0) pos = match.range.first
                        if (tool == "find_symbol") break
                        if ("::" in match.value || line.take(match.range.first).trimEnd().endsWith("::")) {
                            methodReference = true
                            continue
                        }
                        if (callStart.matchesAt(line, match.range.last + 1)) {
                            invocation = true
                            pos = match.range.first
                            break
                        }
                    }
                    var receiverOwner: String? = null
                    if (pos < 0 && pending <= limit) for ((origin, pattern) in aliases) {
                        val match = pattern.find(line) ?: continue
                        receiverOwner = origin
                        pos = match.range.first + 1
                        invocation = true
                        break
                    }
                    if (pos < 0) continue
                    val start = (pos - 70).coerceIn(0, (raw.length - 190).coerceAtLeast(0))
                    matches += Hit(file, path, i + 1, raw.drop(start).take(190).trim(), invocation,
                        methodReference && !invocation, unconfirmed = tool == "find_references")
                    if (receiverOwner != null) {
                        receiverCalls[matches.last()] = receiverOwner
                        pending++
                    }
                    if (matches.size - pending > limit) break
                }
                if (matches.isNotEmpty() || declarations.size != initialCount) remember(file, body)
                if (matches.isNotEmpty()) {
                    if (ranking != null) scores[path] = ranking.score(path, code)
                    groups += matches
                }
            }
            if (groups.size > limit) {
                partial = true
                break
            }
        }
        // A similarly named member is not evidence of a call to an ordinary imported function.
        val resolved = if (receiverCalls.isEmpty()) groups else groups.map { group ->
            group.filter { hit -> receiverCalls[hit]?.let { it in extensions } ?: true }
        }
        val ranked = if (ranking == null) resolved else resolved.sortedByDescending { scores[it.firstOrNull()?.path] ?: 0 }
        val text = rows(ranked, limit, partial)
        if (!references || indexUnavailable) return@withContext text
        val selected = declarations.filter { d -> selections[d.path]?.contains(d.offset) == true }
            .ifEmpty { declarations.filter { parameters != null && focused != null && evidence[it.path]?.file == focused } }
        val chosen = selected.ifEmpty { declarations }
        when {
            partial && selected.isEmpty() -> text.copy(note = "Partial results: search limit reached. Text candidates only.")
            chosen.isEmpty() -> if (text.partial) text else text.copy(note = "Text candidates only. No matching declaration identified.")
            chosen.size != 1 -> text.copy(partial = true,
                note = "Partial results: Ambiguous declaration. Select the declaration or qualify the name. Text candidates only.")
            else -> referenceRows(chosen.single(), text, limit, scoped != null, selected.isNotEmpty() || parameters != null)
        }
    }

    private suspend fun referenceRows(declaration: Declaration, text: Results, limit: Int,
                                      qualified: Boolean, pinned: Boolean): Results {
        val target = evidence.getValue(declaration.path)
        val result = files.referencesAt(target.file, declaration.offset, target.snap.stamp, (limit * 3).coerceIn(1, 128))
        if (result.stale) {
            validateEvidence()
            return text.copy(partial = true, note = "Partial results: IDE document changed or uncommitted. Text candidates only.")
        }
        if (result.declaration == null && !result.ambiguous)
            return text.copy(partial = true, note = "Partial results: ${result.reason}. Text candidates only.")
        if (result.declaration == null || !pinned && result.references.isEmpty() && !result.partial && text.hits.isNotEmpty())
            return if (text.partial) text else text.copy(note = "Text candidates only. IDE could not confirm these references.")
        val groups = result.references.groupBy { it.path }.values.map { sites ->
            val first = sites.first()
            remember(first.target.file, first.target.snap.text)
            sites.groupBy { it.line }.values.map { line ->
                val site = line.firstOrNull { it.invocation } ?: line.firstOrNull { it.methodReference } ?: line.first()
                val body = site.target.snap.text
                val pos = site.range.first
                val start = body.lastIndexOf('\n', pos) + 1
                val end = body.indexOf('\n', pos).let { if (it < 0) body.length else it }
                val from = (pos - 70).coerceIn(start, (end - 190).coerceAtLeast(start))
                Hit(site.target.file, site.path, site.line, body.substring(from, minOf(end, from + 190)).trim(),
                    site.invocation, site.methodReference)
            }
        }
        val rows = rows(groups, limit, result.partial)
        // A missing Java target type or Python source root can prevent partial resolution.
        // Preserve qualified text candidates separately, never as evidence for a pinned overload.
        if (qualified && !pinned && rows.hits.size < limit) {
            val candidates = text.hits.filter { hit ->
                when {
                    hit.methodReference && result.ambiguous -> rows.hits.none { it.location == hit.location }
                    hit.invocation && hit.file.extension == "py" && target.file.extension == "py" ->
                        hit.path != declaration.path && result.references.none { it.path == hit.path }
                    else -> false
                }
            }
            if (candidates.isNotEmpty()) return Results(
                rows.hits + candidates.take(limit - rows.hits.size), true,
                "Partial results: [text candidate] rows could not be confirmed by the IDE.")
        }
        return if (result.reason == null) rows else rows.copy(note = "Partial results: ${result.reason}.")
    }

    private fun rows(resolved: List<List<Hit>>, limit: Int, partial: Boolean): Results {
        // Give each caller file a slot before a heavily used file gets a second one.
        val hits = mutableListOf<Hit>()
        for (row in 0 until (resolved.maxOfOrNull { it.size } ?: 0)) {
            for (group in resolved) {
                val hit = group.getOrNull(row) ?: continue
                if (hits.size == limit) return Results(hits, true)
                hits += hit
            }
        }
        return Results(hits, partial)
    }

    suspend fun resolve(name: String): VirtualFile? {
        read[name]?.let { return it.target.file }
        if (name.isBlank() || name.startsWith('/') || name.split('/').any { it == ".." }) return null
        return paths().find { files.relative(it) == name && files.allowed(it) }
    }

    suspend fun excerpt(file: VirtualFile, first: Int, lines: Int, budget: Int, ref: Attachment? = null,
                        nearby: Boolean = false): String {
        if (!files.allowed(file) || file.length > 800000) throw ServiceProblem("文件已被排除、移动或过大。")
        val path = files.relative(file)
        val prior = evidence[path]
        if (prior != null && (prior.file != file || prior.document.modificationStamp != prior.snap.stamp ||
                prior.disk != DiskVersion.of(file))) changed()
        val src = read.values.find { it.path == path } ?: run {
            val disk = DiskVersion.capture(file)
            val target = readAction {
                val manager = FileDocumentManager.getInstance()
                val doc = manager.getDocument(file) ?: throw ServiceProblem("无法读取文本。")
                if (files.savedOnly && manager.isDocumentUnsaved(doc)) throw ServiceProblem("文件有未保存的编辑。")
                if (doc.textLength > 200000) throw ServiceProblem("文件过长，请选择更小的文件。")
                Target(file, doc, Snapshot(file.path, doc.modificationStamp, doc.text, 0, doc.textLength), disk, false)
            }
            if (prior != null && prior.snap.stamp != target.snap.stamp) changed()
            evidence[path] = target
            Source("F" + (read.size + 1), path, target).also { read[it.id] = it }
        }
        val snap = src.target.snap
        val area = ref?.range
        if (area != null && (snap.stamp != ref.version || area.last >= snap.text.length))
            throw ServiceProblem("选区已变更，请重新添加。")
        if (area != null) selections[path] = area
        // Keep imports and method endings together when a smart search hit fits its existing budget.
        val whole = nearby && area == null && Context.units(snap.text) <= budget && snap.text.count { it == '\n' } < 250
        val start = if (whole) 0 else area?.first ?: snap.text.lineSequence().take(first - 1).sumOf { it.length + 1 }
        if (start > snap.text.length) {
            if (src.ranges.isEmpty()) read.remove(src.id)
            return "$path 超过文件行数"
        }
        val text = if (whole) snap.text else if (area != null) snap.text.substring(area)
            else snap.text.substring(start).lineSequence().take(lines).joinToString("\n")
        val piece = Context.window(text, budget)
        val range = start until start + piece.length
        if (snap.text.isEmpty() && src.ranges.isEmpty()) {
            src.ranges += range
            disclosed += path
            val header = "${src.id} $path L1-L1（空文件）"
            excerpts += Excerpt(path, header, "", 1, src, range)
            return header
        }
        val unseen = src.takeUnread(range)
        if (unseen.isEmpty()) return if (piece.isEmpty()) "$path 此处无内容" else "已读取 " + src.id + " " + path
        disclosed += path
        // Only read-only excerpts can add a gutter. Keep the original source ranges and byte budget.
        var spare = if (numbered) (budget - Context.units(piece)) * 3 else 0
        return unseen.joinToString("\n") { part ->
            // Line-based excerpts omit their trailing separator. It can start the next gap.
            val from = if (part.first > start && part.first < part.last && snap.text[part.first] == '\n')
                part.first + 1 else part.first
            val body = snap.text.substring(from, part.last + 1)
            val row = snap.text.take(from).count { it == '\n' } + 1
            val last = row + body.removeSuffix("\n").count { it == '\n' }
            inspected.getOrPut(path) { mutableListOf() } += row..last
            val label = if (from > 0 && snap.text[from - 1] != '\n') "（行内续段）"
                else if (part.last < snap.text.lastIndex) "（节选）" else ""
            val width = (last - row + 1) * (last.toString().length + 2)
            val shown = if (spare >= width) {
                spare -= width
                body.removeSuffix("\n").lineSequence().mapIndexed { i, line -> "L${row + i}|$line" }.joinToString("\n")
            } else body
            val header = "${src.id} $path L$row-L$last$label\n"
            excerpts += Excerpt(path, header, shown, row, src, part, from)
            header + shown
        }
    }

    companion object {
        private val lineNumbers = Regex("""(?i)行号|逐行|line numbers?|line[- ]by[- ]line""")
        private val identifier = Regex("""[\p{L}_$][\p{L}\p{N}_$]*""")
        private val aliasLanguages = setOf("py", "kt", "kts")
        internal val callStart = Regex("""\s*(?:<[^<>{}();]+>\s*)?[(\{]""")

        private fun withAliases(symbol: Regex, name: String, code: String): Regex {
            val aliases = importedNames(code).filter { (original, local) -> original == name && local != name }
                .map { Regex.escape(it.second) }.distinct().toList()
            if (aliases.isEmpty()) return symbol
            return Regex(symbol.pattern + """|(?<![.\p{L}\p{N}_$])(?:${aliases.joinToString("|")})(?![\p{L}\p{N}_$])""")
        }
        internal val citation = Regex("""([\p{L}\w./ -]+\.\w+)[:#](\d+)(?:-(\d+))?""")
        private val inlineCitation = Regex("""(?<![\w./:-])([\w./-]+\.\w+)[:#](\d+)(?:-(\d+))?""")
        internal val importLine = Regex("""^(?:import\s|from\s+\S+\s+import\s)""")
        private val declarationPrefix = Regex("""\b(class|record|object|interface|def|fun|val|var|enum|type|typealias|function)\s+(?:<[^>]*>\s*)?(?:\w+\.)?$""")
        private val javaMember = Regex("""(?:[\w$<>?,.\[\]]+\s+)+""")

        internal fun isDeclaration(line: String, range: IntRange, extension: String?): Boolean {
            val before = line.take(range.first)
            if (declarationPrefix.containsMatchIn(before)) return true
            val after = line.drop(range.last + 1).trimStart()
            if (extension == "java") {
                val head = before.trimStart()
                return javaMember.matches(head) && head.trimEnd() !in setOf("new", "throw", "return", "case") &&
                    (after.startsWith('(') || after.startsWith(';') || after.startsWith('='))
            }
            return extension !in setOf("kt", "kts") && before.isBlank() &&
                after.startsWith('=') && !after.startsWith("==") && !after.startsWith("=>")
        }
    }
}
