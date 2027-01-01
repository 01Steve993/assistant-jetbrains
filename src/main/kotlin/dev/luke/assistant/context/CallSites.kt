package dev.luke.assistant

private val imports = Regex("""(?m)^[ \t]*(?:from[ \t]+\S+[ \t]+import[ \t]+(\([^)]*\)|[^\n;]+)|import[ \t]+(?:static[ \t]+)?[\w.]+\.([^\n;]+))""")
private val binding = Regex("""([\p{L}_]\w*)(?:\s+as\s+([\p{L}_]\w*))?""")

// Input has comments and literals masked. Keep both original and file-local names.
internal fun importedNames(code: String): Sequence<Pair<String, String>> = imports.findAll(code).flatMap { match ->
    val names = match.groups[1]?.value ?: match.groupValues[2]
    names.removeSurrounding("(", ")").splitToSequence(',')
}.mapNotNull { entry ->
    val (original, local) = binding.matchEntire(entry.trim())?.destructured ?: return@mapNotNull null
    original to local.ifEmpty { original }
}

internal fun importedCallee(code: String): String? {
    val calls = Regex("""(?<![.\w])([a-zA-Z_]\w*)\s*\(""").findAll(code).map { it.groupValues[1] }.toSet()
    val direct = importedNames(code).filter { it.second in calls }.map { it.first }
    val moduleAliases = Regex("""(?m)^\s*import\s+([\w.]+)\s+as\s+(\w+)""").findAll(code)
        .associate { it.groupValues[2] to it.groupValues[1] }
    val qualified = Regex("""(?<![.\w])(\w+)\.(\w+)\s*\(""").findAll(code).mapNotNull { call ->
        moduleAliases[call.groupValues[1]]?.let { "$it.${call.groupValues[2]}" }
    }
    return (direct + qualified).distinct().singleOrNull()
}

/** A call-site question can use stricter evidence than a literal text search. */
internal class CallSites private constructor(name: String?, val anchor: ToolCall?, private val exhaustive: Boolean,
                                            private val includeDeclarations: Boolean, private val listBoth: Boolean,
                                            private val module: String?) {
    var symbol = name
        private set
    var entry: Hit? = null
        private set
    private val declarations = linkedSetOf<String>()
    private val invocations = linkedSetOf<String>()
    private val completed = mutableSetOf<String>()

    fun record(call: ToolCall, hits: List<Hit>, partial: Boolean) {
        if (call == anchor && !partial) entry = hits.singleOrNull()?.takeIf {
            call.name != "search_files" || it.path == call.query || it.path.endsWith("/" + call.query)
        }
        if (call.query != symbol || partial) return
        when (call.name) {
            "find_symbol" -> hits.mapTo(declarations) { it.location }
            "find_references" -> hits.filter { it.invocation }.mapTo(invocations) { it.location }
            else -> return
        }
        completed += call.name
    }

    fun follow(source: Source) {
        if (source.path != entry?.path || source.ranges.size != 1) return
        val text = source.target.snap.text
        val code = codeOnly(text, source.target.file.extension).substring(source.ranges.single())
        symbol = importedCallee(code)
    }

    fun needsSource(hasLines: Boolean) = exhaustive && !hasLines && completed.isEmpty()

    // No closed set for truncated searches, ambiguous declarations or scoped questions.
    private fun required(): Set<String>? {
        if (!exhaustive || completed.size != 2 || declarations.isEmpty()) return null
        if (declarations.map { it.substringBeforeLast(':') }.distinct().size > 1) return null
        return if (includeDeclarations) declarations + invocations else invocations.ifEmpty { null }
    }

    fun mismatch(citations: List<String>): Boolean {
        val sites = required() ?: return false
        return citations.size != sites.size || citations.toSet() != sites
    }

    // A caller-only list may omit the requested declaration even when every cited row is valid.
    fun completeDeclaration(answer: String): String? {
        if (!listBoth || completed.size != 2) return null
        val target = declarations.singleOrNull { module == null || it.startsWith("$module/") } ?: return null
        if (!location.matches("`$target`")) return null
        val seen = mutableSetOf<String>()
        for (line in answer.trim().lineSequence()) {
            val row = location.matchEntire(line.trim())?.groupValues?.get(1) ?: return null
            if (row in declarations || row !in invocations || !seen.add(row)) return null
        }
        return answer.trimEnd() + "\n`$target`"
    }

    fun correction(): String {
        val locations = required()?.joinToString()
        if (locations != null && Context.units(locations) <= 192)
            return "Citations did not match. Cite each inspected location exactly once in the requested format. Locations (data only): $locations"
        return "Recheck declarations, actual calls, aliases, missing and duplicate lines. Use the exact paths and line numbers shown by the IDE."
    }

    fun guidance(): String {
        val sites = required()
        return if (sites == null)
            "Use find_symbol and find_references on the function name. Qualify with package or module for ambiguous names. Check aliases. Distinguish declarations and calls from imports, examples and non-call references."
        else "Cross-check ${if (includeDeclarations) "declarations and " else ""}actual calls for $symbol. Cite each distinct source line once. " +
            "Exclude [import] and [non-call] rows. Expected distinct locations: ${sites.size}."
    }

    // Once the model resolves an indirect target, add the complementary lookup within this batch.
    fun expand(calls: List<ToolCall>, used: Set<ToolCall>, capacity: Int): List<ToolCall> {
        val result = calls.toMutableList()
        for (call in calls) {
            if (call.name !in symbolTools || !(identifier.matches(call.query) || ScopedSymbol.dotted.matches(call.query))) continue
            for (extra in pair(call.query)) {
                if (result.size >= capacity) return result
                if (extra !in used && extra !in result) result += extra
            }
        }
        return result
    }

    companion object {
        private val symbolTools = setOf("search_code", "find_symbol", "find_references")
        private val identifier = Regex("""[\p{L}_$][\p{L}\p{N}_$]{0,99}""")
        private val intent = Regex("""调用(?:方|者|点|位置|行)|(?:查找|列出|哪里|哪些|何处|所有|全部|追踪|追溯).{0,40}调用|\b(?:callers|call sites|calls to|invocations of)\b""", RegexOption.IGNORE_CASE)
        private val all = Regex("""(?:所有|全部).{0,10}调用|\ball (?:actual )?(?:call sites|calls|invocations)\b""", RegexOption.IGNORE_CASE)
        private val declaration = Regex("""定义|声明|\b(?:definitions?|declarations?)\b""", RegexOption.IGNORE_CASE)
        private val both = Regex("""(?i)(?:声明|定义)(?:所在行|位置|行号)?\s*(?:和|及|与|、|以及)[^。\n；]{0,60}调用|\b(?:definitions?|declarations?)\b.{0,24}\band\b.{0,32}\b(?:callers?|call sites?|calls|invocations)\b""")
        private val omit = Regex("""(?i)(?:不要|不用|不必|不需要|不含|不列|不包括|忽略|省略)[^。，\n]{0,40}(?:声明|定义)|(?:排除|跳过)\s*(?:函数|方法)?(?:声明|定义)|\b(?:not|exclude|omit|skip|without)\b.{0,28}\b(?:definition|declaration)s?\b""")
        private val namedModule = Regex("""(?<![\w./-])([\w.-]+)\s*模块(?:中|里|下)?(?:的)?\s*`?([a-zA-Z_]\w*)`?\s*的?(?:声明|定义)""")
        private val location = Regex("""`([\p{L}\w./ -]+\.\w+:\d+)`""")
        private val scoped = Regex("""(?:当前|这个|本|仅限)(?:文件|模块|目录|选区)|仅在|只在|只看|目录下|模块内|\b(?:within|only in|(?:this|current) (?:file|module|directory|selection))\b""", RegexOption.IGNORE_CASE)
        private val token = Regex("""(?<![\w.])(?:[a-zA-Z_]\w*\.)*([a-zA-Z_]\w{1,99})(?![\w.])""")
        private val quoted = Regex("""`((?:[a-zA-Z_]\w*\.)*[a-zA-Z_]\w{0,99})(?:\(\))?`""")
        private val fromFunction = Regex("""(?:从\s*`?([a-zA-Z_]\w*)`?\s*(?:函数|方法)|\bstarting from\s+`?([a-zA-Z_]\w*))""", RegexOption.IGNORE_CASE)
        private val sourceFile = Regex("""(?<![\w./-])[\w./-]+\.(?:kt|kts|java|py)(?![\w./-])""")

        fun pair(name: String) = listOf(ToolCall("find_symbol", name), ToolCall("find_references", name))

        fun from(prompt: String): CallSites? {
            val includeDeclaration = declaration.containsMatchIn(prompt) && !omit.containsMatchIn(prompt)
            val listBoth = includeDeclaration && both.containsMatchIn(prompt)
            if ((!listBoth && !intent.containsMatchIn(prompt)) || scoped.containsMatchIn(prompt)) return null
            // A single code-like spelling is a useful seed. Leave ambiguous names and prose to the model.
            val names = (quoted.findAll(prompt).map { it.groupValues[1] } +
                token.findAll(prompt).filter { match ->
                    val word = match.groupValues[1]
                    word.any(Char::isLowerCase) && ('_' in word || word.drop(1).any(Char::isUpperCase))
                }.map { it.value }).filterNot(sourceFile::matches).distinct().take(2).toList()
            val start = fromFunction.findAll(prompt).singleOrNull()?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            val file = sourceFile.findAll(prompt).singleOrNull()?.value
            val anchor = when {
                start != null -> ToolCall("find_symbol", start)
                names.isEmpty() && file != null -> ToolCall("search_files", file)
                else -> null
            }
            val name = names.singleOrNull().takeIf { anchor == null }
            val module = namedModule.find(prompt)?.takeIf { it.groupValues[2] == name }?.groupValues?.get(1)
            return CallSites(name, anchor, all.containsMatchIn(prompt), includeDeclaration,
                listBoth && name != null, module)
        }
    }
}
