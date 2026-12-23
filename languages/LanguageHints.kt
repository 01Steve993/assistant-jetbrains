package dev.luke.assistant

// Immutable, language-neutral query. Resolution itself stays inside the platform read action.
data class Query(val receiver: String, val type: String, val member: String, val files: Set<String>,
                 val importPath: String, val offset: Int)

object LanguageHints {
    private val cursor = Regex("""([A-Za-z_]\w*)\s*\??\.\s*(\w*)$""")
    private val kotlin = Regex("""\b(?:class|interface|object|typealias|fun|val|var)\s+(?:<[^>]+>\s*)?(?:\w+\.)?(\w+)""")
    private val python = Regex("""\b(?:def|class)\s+(\w+)""")
    private val java = Regex("""(?:\b(?:class|interface|record|enum)\s+(\w+)|^[\w@<>,.\[\] ?]+\s+(\w+)\s*\()""")
    fun query(before: String): Query? {
        val match = cursor.find(before.takeLast(200)) ?: return null
        val (receiver, member) = match.destructured
        val source = before.takeLast(24000)
        val typePatterns = listOf(
            Regex("""\b$receiver\s*:\s*([A-Za-z_]\w*)"""),
            Regex("""\b([A-Z]\w*)(?:<[^>]+>)?\s+$receiver\b"""),
            Regex("""\b$receiver\s*=\s*(?:new\s+)?([A-Za-z_]\w*)\s*\(""")
        )
        val guessed = typePatterns.firstNotNullOfOrNull { it.findAll(source).lastOrNull()?.groupValues?.get(1) }
            ?: receiver
        val imported = Regex("""(?m)^\s*(?:from\s+([\w.]+)\s+)?import\s+([\w.]+)(?:\s+as\s+(\w+))?""")
            .findAll(before.take(16000)).firstOrNull {
                it.groupValues[3].ifBlank { it.groupValues[2].substringAfterLast('.') } == guessed
            }
        val type = imported?.groupValues?.get(2)?.substringAfterLast('.') ?: guessed
        val path = imported?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }.orEmpty()
        val snake = type.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()
        val files = linkedSetOf("$type.kt", "$type.java", "$snake.py", "$type.py")
        if (path.isNotBlank()) files.add(path.substringAfterLast('.') + ".py")
        return Query(receiver, type, member, files, path, before.length - match.value.length)
    }

    fun extract(q: Query, file: String, body: String, rank: Int): List<Hint> {
        val name = file.substringAfterLast('/')
        val signature = when {
            name.endsWith(".py") -> python
            name.endsWith(".java") -> java
            else -> kotlin
        }
        val declares = Regex("""\b(?:class|interface|record|object)\s+${q.type}\b""").containsMatchIn(body)
        val primary = name in q.files || declares || rank >= 90
        val call = Regex("""\b${q.receiver}\??\.(\w+)\s*\(""")
        val result = mutableListOf<Hint>()
        val lines = body.lines()
        for ((i, raw) in lines.withIndex()) {
            if (result.size >= 32) break
            val line = raw.trim().take(420)
            if (line.isEmpty() || line.startsWith("//") || line.startsWith("#")) continue
            val invocation = call.find(line)
            if (invocation != null && invocation.groupValues[1].startsWith(q.member, true)) {
                result += Hint(file, line, true, rank + if (body.contains(q.type)) 10 else 0)
            }
            val extension = line.contains("fun " + q.type + ".")
            if (!primary && !extension) continue
            val match = signature.find(line) ?: continue
            val symbol = match.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: continue
            if (symbol != q.type && !symbol.startsWith(q.member, true)) continue
            if (line.startsWith("return ") || line.startsWith("private ") || line.startsWith("if ")) continue
            var code = line
            var j = i + 1
            while (code.contains('(') && !code.contains(')') && j < minOf(lines.size, i + 6)) {
                code += " " + lines[j++].trim()
            }
            code = code.substringBefore('{').substringBefore(" = ").let { shortened ->
                if (code.contains(')') && !shortened.contains(')')) code.substringBefore('{').substringBeforeLast(')') + ")"
                else shortened
            }.trim()
            val exact = q.importPath.isNotEmpty() && (file.contains(q.importPath.replace('.', '/')) ||
                body.contains("package " + q.importPath.substringBeforeLast('.')))
            val score = rank + (if (exact) 50 else 0) + (if (symbol == q.type) 12 else 0) + (if (extension) 30 else 0)
            result += Hint(file, code, false, score)
        }
        return result
    }
}
