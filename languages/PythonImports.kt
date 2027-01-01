package dev.luke.assistant

// Retain only explicit, top-level imports that the example actually uses.
internal object PythonImports {
    private val statement = Regex("""(?:from [\w.]+ import |import )([a-zA-Z_]\w*(?:\.\w+)*)(?: as ([a-zA-Z_]\w*))?""")
    private val use = Regex("""(?<![\w.])([a-zA-Z_]\w*)[ \t]*[(.]""")

    private fun binding(line: String): String? {
        val (path, alias) = statement.matchEntire(line)?.destructured ?: return null
        return alias.ifEmpty { path.substringBefore('.') }
    }

    fun include(lines: List<String>, start: Int, excerpt: String): String {
        val room = 11 - excerpt.count { it == '\n' }
        if (room <= 0) return excerpt
        val used = use.findAll(codeOnly(excerpt, "py")).map { it.groupValues[1] }.toSet()
        if (used.isEmpty()) return excerpt
        val imports = lines.asSequence().take(start).map { it.trimEnd() }
            .filter { binding(it) in used }.distinct().take(room).toList()
        if (imports.isEmpty()) return excerpt
        val sample = (imports + excerpt).joinToString("\n")
        return if (Context.units(sample) <= 240) sample else excerpt
    }

    // Only flag a new bare call or module use with no possible binding in the complete target.
    fun missing(sample: String, original: String, revised: String): String? {
        val imports = sample.lineSequence().mapNotNull(::binding).toList()
        if (imports.isEmpty()) return null
        val code = codeOnly(revised, "py")
        if (Regex("""\bimport\s+\*""").containsMatchIn(code)) return null
        for (name in imports) {
            val word = Regex("""(?<![\w.])${Regex.escape(name)}\b""")
            if (word.containsMatchIn(original) || Regex("""\b(?:class|def)\s+${Regex.escape(name)}\b""").containsMatchIn(code)) continue
            val matches = word.findAll(code).toList()
            if (matches.isNotEmpty() && matches.all { use.matchesAt(code, it.range.first) }) return name
        }
        return null
    }
}
