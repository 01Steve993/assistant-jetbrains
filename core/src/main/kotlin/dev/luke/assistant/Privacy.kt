package dev.luke.assistant

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Per-request policy. Deny-only rules: a later negation cannot override a more restrictive rule. */
class Privacy(root: Path, private val extra: String = "") {
    private val base = root.toAbsolutePath().normalize()
    private val real = base.toRealPath()
    private val rules = mutableMapOf<Path, List<Regex>>()
    private val privateName = Regex(
        """(?i)(?:\.env(?:\..*)?|\.netrc|\.npmrc|\.pypirc|\.git.*|\.aiignore|\.noai|local\.properties|gradle\.properties|google-services\.json|.*(?:secret|credentials|keystore|password|private[_-]?key).*|id_(?:rsa|ed25519|ecdsa).*|.*\.(?:pem|key|jks|p12|pfx|der|kdbx|crt))"""
    )
    companion object {
        private val ignored = setOf(".git",".idea",".gradle",".venv","venv","build","dist","out","target","node_modules","__pycache__",".kotlin")
        fun ignoresDirectory(name: String) = name.lowercase() in ignored
    }

    fun allows(path: Path) = checkPath(path, false)
    fun canDescend(path: Path) = checkPath(path, false, directory = true)
    fun destination(name: String): Path? {
        if (name.isBlank() || name.length > 512 || name.any { it.isISOControl() || it in "\\:<>" } ||
            name.split('/').any { it.isBlank() || it == "." || it == ".." || it != it.trim() }) return null
        return base.resolve(name).takeIf { checkPath(it, true) }
    }

    private fun checkPath(path: Path, new: Boolean, directory: Boolean = false): Boolean = runCatching {
        val file = path.toAbsolutePath().normalize()
        if (!file.startsWith(base)) return false
        if (new) {
            if (!Files.notExists(file, NOFOLLOW_LINKS)) return false
        } else {
            if (directory) {
                if (!Files.isDirectory(file, NOFOLLOW_LINKS)) return false
            } else {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return false
                if ("unix" in file.fileSystem.supportedFileAttributeViews() &&
                    Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS) != 1) return false
            }
            if (file.toRealPath() != real.resolve(base.relativize(file))) return false
        }
        val relative = base.relativize(file)
        // A literal backslash on Unix cannot be represented by our portable project paths.
        if (relative.any { part ->
                val name = part.toString()
                '\\' in name || name.any(Char::isISOControl) || ignoresDirectory(name) || privateName.matches(name)
            }) return false
        var dir = base
        for (part in relative) {
            if (new && Files.exists(dir, NOFOLLOW_LINKS) && (!Files.isDirectory(dir, NOFOLLOW_LINKS) || dir.toRealPath() != real.resolve(base.relativize(dir)))) return false
            if (Files.exists(dir.resolve(".noai"), NOFOLLOW_LINKS)) return false
            val name = dir.relativize(file).toString().replace('\\','/')
            val matchers = rules.getOrPut(dir) {
                val lines = mutableListOf<String>()
                if (dir == base) lines.addAll(extra.lines())
                for (rule in listOf(".aiignore", ".gitignore")) {
                    val config = dir.resolve(rule)
                    if (Files.exists(config, NOFOLLOW_LINKS)) {
                        check(Files.isRegularFile(config, NOFOLLOW_LINKS) && Files.size(config) <= 262144)
                        lines += Files.readAllLines(config)
                    }
                }
                lines.mapNotNull { glob(it.trim()) }
            }
            if (matchers.any { it.matches(name) }) return false
            dir = dir.resolve(part)
        }
        true
    }.getOrDefault(false)

    private fun glob(pattern: String): Regex? {
        if (pattern.isBlank() || pattern.startsWith('#') || pattern.startsWith('!')) return null
        val p = pattern.trimEnd('/').removePrefix("/")
        val sb = StringBuilder(if (pattern.startsWith('/') || p.contains('/')) "^" else "^(?:.*/)?")
        var i = 0
        while (i < p.length) {
            when {
                p.startsWith("**/", i) -> { sb.append("(?:.*/)?"); i += 3 }
                p.startsWith("**", i) -> { sb.append(".*"); i += 2 }
                p[i] == '*' -> { sb.append("[^/]*"); i++ }
                p[i] == '?' -> { sb.append("[^/]"); i++ }
                p[i] == '[' && p.indexOf(']', i + 1) > i -> {
                    val close = p.indexOf(']', i + 1)
                    sb.append(p.substring(i, close + 1).replace("[!", "[^")); i = close + 1
                }
                else -> sb.append(Regex.escape(p[i++].toString()))
            }
        }
        return Regex(sb.append("(?:/.*)?$").toString(), RegexOption.IGNORE_CASE)
    }
}
