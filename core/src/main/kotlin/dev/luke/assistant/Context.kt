package dev.luke.assistant

data class Hint(val source: String, val code: String, val isExample: Boolean, val score: Int)

object Context {
    // This is a local estimate, not a billing counter. Leave room for non-Latin identifiers.
    fun units(text: String): Int = (text.sumOf { if (it.code > 127) 4L else 1L } / 3.0).let { kotlin.math.ceil(it).toInt() }

    fun window(s: String, budget: Int, tail: Boolean = false): String {
        val size = minOf(budget * 3, s.length)
        val range = if (tail) s.lastIndex downTo s.length - size else 0 until size
        var remaining = budget * 3
        var n = 0
        for (i in range) {
            remaining -= if (s[i].code > 127) 4 else 1
            if (remaining < 0) break
            n++
        }
        val result = if (tail) s.takeLast(n) else s.take(n)
        return result.trimStart { it.isLowSurrogate() }.trimEnd { it.isHighSurrogate() }
    }

    fun build(before: String, after: String, hints: List<Hint>, python: Boolean, budget: Int = 4096): Infill {
        val suffix = window(after, budget / 8)
        val comment = if (python) "# " else "// "
        val context = StringBuilder()
        val seen = hashSetOf<String>()
        var examples = 0
        for (hint in hints.sortedWith(compareBy<Hint> { it.isExample }.thenByDescending { it.score })) {
            if (hint.isExample && examples >= 2) continue
            val code = hint.code.lineSequence().joinToString(" ") { it.trim() }.take(420)
            if (code.isBlank() || !seen.add(code)) continue
            val next = comment + hint.source.replace(Regex("[\\r\\n]")," ") + " | " + code + "\n"
            val cap = if (hint.isExample) budget * 3 / 8 else budget / 4
            if (units(context.toString()) + units(next) > cap) continue
            context.append(next)
            if (hint.isExample) examples++
        }
        val prefix = window(before, budget - units(suffix) - units(context.toString()), true)
        return Infill(context.toString() + prefix, suffix)
    }
}
