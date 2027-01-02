package dev.luke.assistant

internal data class Parameter(val name: String, val type: String)

/** A small, deliberately bounded subset. Only PSI-confirmed sites can use these edits. */
internal data class CallableHeader(
    val name: String, val start: Int, val open: Int, val end: Int, val parameters: List<Parameter>
) {
    companion object {
        private val kotlin = Regex("""\bfun\s+(?:[\w.<>?]+\.)?(\w+)\s*\(""")
        private val java = Regex("""(?m)^[ \t]*(?:(?:public|private|protected|static|final|synchronized|abstract|default|native)\s+)*(?!return\b|new\b|throw\b)[\w.$<>?\[\]]+\s+([\w$]+)\s*\(""")
        private val python = Regex("""\bdef\s+(\w+)\s*\(""")
        private val named = Regex("""([A-Za-z_]\w*)\s*:\s*([\w.<?>\[\]]+)""")
        private val typed = Regex("""(?:final\s+)?([\w.$<>\[\]]+)\s+([A-Za-z_$][\w$]*)""")
        private val simple = Regex("""[A-Za-z_]\w*""")

        fun at(text: String, extension: String, offset: Int): CallableHeader? {
            if (offset !in 0..text.length) return null
            val masked = codeOnly(text, extension)
            return declarations(masked, extension, offset).firstOrNull { offset in it.start..it.end }
        }

        internal fun declarations(masked: String, ext: String, before: Int): Sequence<CallableHeader> {
            val pattern = when (ext) {
                "kt", "kts" -> kotlin
                "py" -> python
                "java" -> java
                else -> return emptySequence()
            }
            return pattern.findAll(masked, (before - 2500).coerceAtLeast(0))
                .takeWhile { it.range.first <= before }.mapNotNull { match ->
                    val id = match.groups[1] ?: return@mapNotNull null
                    val open = match.range.last
                    val close = closingParen(masked, open) ?: return@mapNotNull null
                    val body = masked.substring(open + 1, close).trim()
                    val parts = if (body.isEmpty()) emptyList() else body.split(',')
                    val params = parts.map {
                        val part = it.trim()
                        when {
                            ext == "java" -> {
                                val groups = typed.matchEntire(part)?.groupValues ?: return@mapNotNull null
                                Parameter(groups[2], groups[1])
                            }
                            ext == "py" && part.matches(simple) -> Parameter(part, "")
                            else -> {
                                val groups = named.matchEntire(part)?.groupValues ?: return@mapNotNull null
                                Parameter(groups[1], groups[2])
                            }
                        }
                    }
                    if (params.distinctBy { it.name }.size != params.size) return@mapNotNull null
                    CallableHeader(id.value, id.range.first, open, close, params)
                }
        }
    }

    fun change(before: String, after: String, extension: String): SignatureEdit? {
        val updated = at(after, extension, start) ?: return null
        if (updated.start != start || before.substring(0, start) != after.substring(0, start) ||
            before.substring(end + 1) != after.substring(updated.end + 1)) return null
        if (name != updated.name && parameters == updated.parameters) return SignatureEdit(this, updated)
        if (name == updated.name && parameters.size + 1 == updated.parameters.size &&
            parameters == updated.parameters.dropLast(1)) return SignatureEdit(this, updated)
        return null
    }
}

private fun closingParen(code: String, open: Int): Int? {
    var depth = 0
    for (i in open until minOf(open + 1024, code.length)) {
        if (code[i] == '(') depth++
        if (code[i] == ')' && --depth == 0) return i
    }
    return null
}

internal data class SignatureEdit(val before: CallableHeader, val after: CallableHeader) {
    fun atCall(text: String, name: IntRange, ext: String): CallEdit? {
        if (name.first < 0 || name.isEmpty() || name.last >= text.length) return null
        val code = codeOnly(text, ext)
        val spelling = code.substring(name)
        if (spelling.isBlank() || spelling != text.substring(name)) return null
        val open = code.indexOfFirstAfterName(name.last + 1) ?: return null
        val close = closingParen(code, open) ?: return null
        if (before.name != after.name) {
            if (spelling != before.name) return null // A file-local alias stays unchanged.
            return CallEdit(name.first, name.last + 1, after.name)
        }
        val location = CallEdit(close, close)
        val content = text.substring(open + 1, close)
        var depth = 0
        var count = if (content.isBlank()) 0 else 1
        for (i in open + 1 until close) {
            when (code[i]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                ',' -> if (depth == 0) count++
                '=', '*', '<', '>' -> if (depth == 0) return location
            }
        }
        if (depth != 0 || content.trimEnd().endsWith(',')) return location
        val implicit = ext == "py" && before.parameters.firstOrNull()?.name in setOf("self", "cls")
        val oldCount = before.parameters.size - if (implicit) 1 else 0
        if (count == oldCount + 1) return null
        if (count != oldCount) return location
        val extra = after.parameters.last()
        val caller = CallableHeader.declarations(code, ext, name.first).lastOrNull { it.end < name.first } ?: return location
        val gap = code.substring(caller.end + 1, name.first)
        // Do not lift a variable from an earlier, unrelated function.
        if (ext == "py") {
            if ('\n' in gap && gap.substringAfterLast('\n').firstOrNull()?.isWhitespace() != true ||
                Regex("""\n\S""").containsMatchIn(gap)) return location
        } else if ('}' in gap || "fun " in gap || ('{' !in gap && ('=' !in gap || '\n' in gap))) return location
        val suffix = extra.name.replaceFirstChar { it.uppercaseChar() }
        val available = caller.parameters.filter { p ->
            val related = p.name == extra.name || p.name.endsWith("_" + extra.name) ||
                (p.name.length > extra.name.length && p.name.endsWith(suffix))
            related && (extra.type.isEmpty() || extra.type == p.type) &&
                !Regex("""\b${Regex.escape(p.name)}\s*=(?!=)""").containsMatchIn(gap)
        }.map { it.name }.filter { it !in setOf("self", "cls") }
        if (available.isEmpty()) return location
        val separator = if (count == 0) "" else ", "
        if (extra.name in available) return CallEdit(close, close, separator + extra.name)
        return location.copy(options = available.take(6), separator = separator)
    }

    private fun String.indexOfFirstAfterName(start: Int): Int? {
        var i = start
        while (i < length && this[i].isWhitespace()) i++
        return i.takeIf { getOrNull(it) == '(' }
    }
}

internal data class CallEdit(val start: Int, val end: Int, val replacement: String? = null,
                             val options: List<String> = emptyList(), val separator: String = "") {
    fun preview(text: String) = text.replaceRange(start, end, requireNotNull(replacement))
    fun complete(identifier: String): CallEdit? =
        if (identifier in options) copy(replacement = separator + identifier, options = emptyList()) else null
}
