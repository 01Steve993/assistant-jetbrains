package dev.luke.assistant

/** Publish only a self-contained prefix whose bytes cannot be dropped by suffix trimming. */
internal class InlineFirstLine(suffix: String) {
    private val buffer = StringBuilder()
    private var done = suffix.isNotEmpty() && !suffix.startsWith('\n')

    fun add(piece: String): String? {
        if (done || piece.isEmpty()) return null
        val firstPiece = buffer.isEmpty()
        if (buffer.length + piece.length > 1024) {
            done = true
            return null
        }
        buffer.append(piece)
        val newline = buffer.indexOf("\n")
        if (newline < 0) return null
        // A non-streamed response may include the entire answer and an error in a single event.
        if (firstPiece) done = true
        val next = buffer.substring(newline + 1).trimStart().firstOrNull() ?: return null
        if (done) return null
        done = true
        if (!next.isLetter() && next !in "_$") return null
        val line = buffer.substring(0, newline).removeSuffix("\r").trimEnd()
        if (line.isBlank() || line.any { it.isISOControl() && it != '\t' } ||
            Suggestions.clean(line, "") != line || !closed(line)) return null
        return line
    }

    private fun closed(line: String): Boolean {
        if (line.last() !in ")]\"';" && !line.last().isLetterOrDigit() && line.last() != '_') return false
        var quote: Char? = null
        var escaped = false
        val stack = ArrayDeque<Char>()
        for (c in line) {
            when {
                escaped -> escaped = false
                quote != null -> if (c == '\\') escaped = true else if (c == quote) quote = null
                c == '\'' || c == '"' -> quote = c
                c == '(' -> stack.addLast(')')
                c == '[' -> stack.addLast(']')
                c == ')' || c == ']' -> if (stack.removeLastOrNull() != c) return false
                c == '{' || c == '}' || c == '`' -> return false
            }
        }
        return quote == null && stack.isEmpty()
    }
}
