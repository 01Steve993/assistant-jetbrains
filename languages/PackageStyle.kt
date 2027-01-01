package dev.luke.assistant

internal class PackageStyle(name: String, private val extension: String, source: CharSequence, focus: String) {
    private val python = extension == "py"
    private val isTestName = isTest(name)
    private val role = words(name)
    private val nearby = words(focus)
    private val names = identifiers(focus)
    val packageName = if (python) "" else packageOf(codeOnly(source.take(12000).toString(), extension))

    fun affinity(stem: String) = words(stem).count { it in role }

    fun example(stem: String, body: String): Pair<Int, String>? {
        if (isTest(stem) != isTestName) return null
        val code = codeOnly(body, extension)
        if (!python && packageOf(code) != packageName) return null
        val lines = code.lines()
        val method = when (extension) {
            "py" -> pythonMethod
            "java" -> javaMethod
            else -> kotlinMethod
        }
        fun signature(index: Int) = lines[index].take(300).substringBefore('{').substringBefore('=')
        val index = lines.indices.filter {
            val line = lines[it].take(300)
            // A Java record header looks like a method with a return type.
            method.containsMatchIn(line) && !(extension == "java" && type.containsMatchIn(line))
        }.maxByOrNull {
            words(signature(it)).count { key -> key in nearby }
        } ?: lines.indexOfFirst { type.containsMatchIn(it) }.takeIf { it >= 0 } ?: return null
        val roleScore = affinity(stem)
        // One fragment of two unrelated compound names is weak evidence for a style match.
        if (roleScore == 0 && nearby.isNotEmpty()) {
            val header = signature(index)
            if (words(header).count { it in nearby } < 2 && identifiers(header).none { it in names }) return null
        }
        val indent = lines[index].takeWhile(Char::isWhitespace)
        var start = index
        while (start > 0 && start > index - 3 && lines[start - 1].startsWith(indent + "@")) start--
        var end = index + 1
        while (end < minOf(lines.size, start + 12)) {
            val line = lines[end]
            if (line.isNotBlank() && line.takeWhile(Char::isWhitespace).length <= indent.length) {
                if (line.trim() in setOf("}", ")")) end++
                break
            }
            end++
        }
        val block = body.lineSequence().drop(start).take(end - start).joinToString("\n").trimEnd()
        val excerpt = if (Context.units(block) <= 240) block
            else Context.window(block, 240).substringBeforeLast('\n', "").trimEnd()
        if (excerpt.count { it == '\n' } < index - start || excerpt.isBlank()) return null
        val overlap = words(lines.subList(index, end).joinToString(" ")).count { it in nearby }
        val sample = if (python) PythonImports.include(lines, start, excerpt) else excerpt
        return (roleScore * 5 + minOf(overlap, 10)) to sample
    }

    companion object {
        private val packageLine = Regex("""(?m)^[ \t]*package[ \t]+([\p{L}\p{N}_.`$]+)""")
        private val pythonMethod = Regex("""^\s*(?:async\s+)?def\s+\w+\s*\(""")
        private val kotlinMethod = Regex("""^\s*(?:\w+\s+)*fun\s+[^()=]+\(""")
        private val javaMethod = Regex("""^\s*(?!(?:return|throw|new)\b)(?:[\w$<>?,.\[\]]+\s+)+[\w$]+\s*\(""")
        private val type = Regex("""^\s*(?:\w+\s+)*(?:class|interface|object|enum|record)\s+\w""")
        private val parts = Regex("""[A-Z]+(?=[A-Z][a-z]|\b)|[A-Z]?[a-z]+|[A-Z]+""")
        private val identifier = Regex("""[a-zA-Z_]\w*""")
        private val common = setOf("class", "interface", "record", "public", "private", "protected", "static", "final",
            "return", "def", "fun", "val", "var", "void", "int", "long", "double", "float", "boolean", "string")

        private fun packageOf(code: String) = packageLine.find(code)?.groupValues?.get(1).orEmpty()
        private fun isTest(name: String) = name.startsWith("test_") || name.endsWith("Test") || name.endsWith("Tests")
        private fun identifiers(text: String) = words(text, identifier)
        private fun words(text: String, pattern: Regex = parts) = pattern.findAll(text).map { it.value.lowercase() }
            .filter { it.length > 1 && it !in common }.toSet()
    }
}
