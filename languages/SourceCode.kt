package dev.luke.assistant

// Preserve offsets and newlines even when the IDE has no language plugin for this file.
internal fun codeOnly(text: String, extension: String?): String {
    val python = extension == "py"
    if (!python && extension != "kt" && extension != "kts" && extension != "java") return text
    val code = text.toCharArray()
    var i = 0
    while (i < text.length) {
        val start = i
        val c = text[i]
        when {
            python && c == '#' || !python && text.startsWith("//", i) ->
                i = text.indexOf('\n', i).let { if (it < 0) text.length else it }
            !python && text.startsWith("/*", i) ->
                i = text.indexOf("*/", i + 2).let { if (it < 0) text.length else it + 2 }
            c == '"' || c == '\'' -> {
                val delimiter = if (c == '"') "\"\"\"" else "'''"
                val triple = text.startsWith(delimiter, i)
                i += if (triple) 3 else 1
                while (i < text.length) {
                    if (text[i] == '\\' && (!triple || python || extension == "java")) {
                        i = minOf(i + 2, text.length)
                    } else if (text[i] == c && (!triple || text.startsWith(delimiter, i))) {
                        i += if (triple) 3 else 1
                        break
                    } else if (!triple && text[i] == '\n') break
                    else i++
                }
            }
            else -> { i++; continue }
        }
        for (j in start until i) if (code[j] != '\n') code[j] = ' '
    }
    return code.concatToString()
}
