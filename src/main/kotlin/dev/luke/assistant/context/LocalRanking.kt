package dev.luke.assistant

// Scores order candidates within existing file and token caps. They never establish symbol identity.
internal class LocalRanking(current: String, before: String, private val name: String) {
    private val folder = current.substringBeforeLast('/', "")
    private val header = codeOnly(before.take(16000), current.substringAfterLast('.'))
    private val pkg = packageName.find(header)?.groupValues?.get(1)
    private val packagePath = pkg?.let { "/" + it.replace('.', '/') }
    private val imports = importPath.findAll(header).mapNotNull { m ->
        val (module, imported, jvm) = m.destructured
        when {
            module.isNotEmpty() && imported == name -> module
            jvm.substringAfterLast('.') == name -> jvm
            else -> null
        }
    }.take(16).toSet()
    private val paths = imports.flatMap { listOf(it, it.substringBeforeLast('.', "")) }
        .filter(String::isNotEmpty).map { "/" + it.replace('.', '/') }
    private val usage = Regex("""(?<![\w$])${Regex.escape(name)}\s*\(""")

    fun pathScore(path: String): Int {
        val stem = path.substringBeforeLast('.')
        val parent = path.substringBeforeLast('/', "")
        var score = if (parent == folder) 10 else 0
        if (packagePath != null && ("/$parent").endsWith(packagePath)) score += 12
        if (stem.substringAfterLast('/') == name) score += 8
        if (paths.any { ("/$stem").endsWith(it) }) score += 36
        return score
    }

    fun score(path: String, code: String): Int {
        val peer = packageName.find(code.take(16000))?.groupValues?.get(1)
        var score = pathScore(path)
        if (peer != null && peer == pkg) score += 24
        if (peer != null && imports.any { it == "$peer.$name" ||
                it == "$peer.${path.substringAfterLast('/').substringBeforeLast('.')}.$name" }) score += 60
        if (usage.containsMatchIn(code)) score += 6
        return score
    }

    companion object {
        private val packageName = Regex("""(?m)^[ \t]*package[ \t]+([\w.]+)""")
        private val importPath = Regex("""(?m)^[ \t]*(?:from[ \t]+([\w.]+)[ \t]+import[ \t]+(\w+)|import[ \t]+(?:static[ \t]+)?([\w.]+))""")
    }
}

private val spaces = Regex("""\s+""")

// An explicitly named Kotlin parameter list can disambiguate overloads. A call with values,
// an empty pair of parentheses in prose, or several signatures does not select a declaration.
internal fun typedParameters(request: String?, name: String): String? {
    if (request == null || name !in request) return null
    val signature = Regex("""(?<![\w$])${Regex.escape(name)}\s*\(([^()\n]{1,320})\)""")
    return signature.findAll(request).map { it.groupValues[1] }.filter { ':' in it }
        .map { spaces.replace(it, "") }.distinct().take(2).singleOrNull()
}

internal fun matchesParameters(code: String, after: Int, parameters: String): Boolean {
    val suffix = code.substring(after, minOf(after + 360, code.length)).trimStart()
    return suffix.startsWith('(') && ')' in suffix &&
        spaces.replace(suffix.substring(1, suffix.indexOf(')')), "") == parameters
}
