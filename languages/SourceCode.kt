package dev.luke.assistant

private fun formattedPrefix(text: String, quote: Int): Int {
    val length = when {
        text.regionMatches(quote - 2, "fr", 0, 2, true) || text.regionMatches(quote - 2, "rf", 0, 2, true) -> 2
        text.getOrNull(quote - 1)?.lowercaseChar() == 'f' -> 1
        else -> return 0
    }
    val before = text.getOrNull(quote - length - 1)
    return if (before == '_' || before?.isLetterOrDigit() == true) 0 else length
}

// Preserve offsets and newlines even when the IDE has no language plugin for this file.
internal fun codeOnly(text: String, extension: String?): String {
    val python = extension == "py"
    val kotlin = extension == "kt" || extension == "kts"
    if (!python && !kotlin && extension != "java") return text
    val code = text.toCharArray()
    // Each interpolation remembers its enclosing quote and the brace depth to return to.
    val templates = ArrayDeque<Pair<Int, String>>()
    var depth = 0
    var quote: String? = null
    var formatted = false
    var i = 0
    while (i < text.length) {
        val start = i
        val c = text[i]
        val delimiter = quote
        when {
            delimiter != null -> when {
                formatted && delimiter == "}" && c == '}' -> {
                    quote = templates.removeLast().second
                    i++
                }
                formatted && c == '{' -> {
                    if (delimiter != "}" && text.startsWith("{{", i)) i += 2
                    else {
                        templates.addLast(depth to delimiter)
                        quote = null
                        i++
                    }
                }
                text.startsWith(delimiter, i) -> {
                    i += delimiter.length
                    quote = null
                }
                formatted && c == '\\' && text.getOrNull(i + 1) == '{' -> i++
                c == '\\' && (delimiter.length == 1 || !kotlin) -> i = minOf(i + 2, text.length)
                c == '\n' && delimiter.length == 1 -> quote = null
                kotlin && delimiter[0] == '"' && c == '$' -> {
                    i++
                    code[start] = ' '
                    if (text.getOrNull(i) == '{') {
                        templates.addLast(depth to delimiter)
                        quote = null
                        code[i++] = ' '
                    } else {
                        // In "$name()" only the name is executable, the parentheses are literal.
                        while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                    }
                    continue
                }
                else -> i++
            }
            templates.isNotEmpty() && c == '}' && templates.last().first == depth -> {
                quote = templates.removeLast().second
                formatted = python
                i++
            }
            // Format text is literal, except for nested replacements such as {value:>{width()}}.
            python && c == ':' && templates.isNotEmpty() && templates.last().first == depth -> {
                quote = "}"
                formatted = true
                i++
            }
            python && c == '#' || !python && text.startsWith("//", i) ->
                i = text.indexOf('\n', i).let { if (it < 0) text.length else it }
            !python && text.startsWith("/*", i) -> {
                i += 2
                var level = 1
                while (i < text.length && level > 0) when {
                    kotlin && text.startsWith("/*", i) -> { i += 2; level++ }
                    text.startsWith("*/", i) -> { i += 2; level-- }
                    else -> i++
                }
            }
            c == '"' || c == '\'' -> {
                val triple = if (c == '"') "\"\"\"" else "'''"
                val opening = if (text.startsWith(triple, i)) triple else c.toString()
                val prefix = if (python) formattedPrefix(text, i) else 0
                formatted = prefix > 0
                if (formatted) code.fill(' ', i - prefix, i)
                quote = opening
                i += opening.length
            }
            else -> {
                if (templates.isNotEmpty()) {
                    if (c == '{' || python && (c == '(' || c == '[')) depth++
                    if (depth > templates.last().first && (c == '}' || python && (c == ')' || c == ']'))) depth--
                }
                i++
                continue
            }
        }
        for (j in start until i) if (code[j] != '\n') code[j] = ' '
    }
    return code.concatToString()
}
