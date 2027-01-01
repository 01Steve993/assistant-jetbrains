package dev.luke.assistant

data class Hint(val source: String, val code: String, val isExample: Boolean, val score: Int)
data class StyleExample(val path: String, val code: String)

object Context {
    const val DEFAULT_WINDOW = 32768
    val windowLimits = 4096..2097152
    const val DEFAULT_FILL_LIMIT = 512
    val fillLimits = 1..4096
    private val member = Regex("""(?:\b[\p{L}_$][\p{L}\p{N}_$]*|[)\]])\??\.[\p{L}\p{N}_$]*$""")
    private val typeHeader = Regex("""\b(?:class|interface|object|enum|record)\s+\w""")
    private val pythonBlock = Regex("""^(?:async\s+)?(?:def|class|if|elif|else|for|while|with|try|except|finally|match|case)\b""")

    private fun suggestedLimit(prefix: String, suffix: String, python: Boolean): Int {
        val line = prefix.substringAfterLast('\n').trim()
        if (member.containsMatchIn(line)) return 64
        val right = suffix.substringBefore('\n').trimStart()
        if (right.isNotEmpty() && !right.startsWith('}')) return 128

        fun comment(s: String) = if (python) s.startsWith('#') else s.startsWith("//") || s.endsWith("*/")
        val code = prefix.trimEnd()
        val head = code.substringAfterLast('\n').trimStart()
        if (line.isEmpty() && comment(head)) return 512
        val block = if (python) head.endsWith(':') && pythonBlock.containsMatchIn(head) else head.endsWith('{')
        if (!block) return 128
        val previous = code.substringBeforeLast('\n', "").trimEnd().substringAfterLast('\n').trimStart()
        return if (typeHeader.containsMatchIn(head) || comment(previous)) 512 else 256
    }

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

    fun build(before: String, after: String, hints: List<Hint>, python: Boolean, budget: Int = 4096,
              maxTokens: Int = DEFAULT_FILL_LIMIT, adaptive: Boolean = true, style: StyleExample? = null): Infill {
        val suffix = window(after, budget / 8)
        val comment = if (python) "# " else "// "
        val context = StringBuilder()
        val sample = style?.let {
            val lines = it.code.lineSequence().joinToString("\n") { line -> comment + line }
            "${comment}Same-package style only: ${it.path}\n$lines\n"
        }?.takeIf { units(it) <= budget / 8 }.orEmpty()
        val seen = hashSetOf<String>()
        var examples = 0
        for (hint in hints.sortedWith(compareBy<Hint> { it.isExample }.thenByDescending { it.score })) {
            if (hint.isExample && examples >= 2) continue
            val code = hint.code.lineSequence().joinToString(" ") { it.trim() }.take(420)
            if (code.isBlank() || !seen.add(code)) continue
            val next = comment + hint.source.replace(Regex("[\\r\\n]")," ") + " | " + code + "\n"
            val cap = if (hint.isExample) budget * 3 / 8 - units(sample) else budget / 4
            if (units(context.toString()) + units(next) > cap) continue
            context.append(next)
            if (hint.isExample) examples++
        }
        context.append(sample)
        val prefix = window(before, budget - units(suffix) - units(context.toString()), true)
        val limit = if (adaptive) minOf(maxTokens, suggestedLimit(prefix, suffix, python)) else maxTokens
        return Infill(context.toString() + prefix, suffix, limit)
    }
}
