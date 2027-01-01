package dev.luke.assistant

// Conservative import matching is also available in IDEs without the target language plugin.
internal class ScopedSymbol(private val query: String) {
    val name = query.substringAfterLast('.')
    private val owner = query.substringBeforeLast('.')

    fun pattern(path: String, code: String, declarations: Boolean): Regex? {
        val python = path.endsWith(".py")
        val pkg = if (python) path.substringBeforeLast('/', "").replace('/', '.') else
            packageName.find(code)?.groupValues?.get(1).orEmpty()
        val type = path.substringAfterLast('/').substringBeforeLast('.')
        val local = listOf(pkg, type).filter(String::isNotEmpty).joinToString(".")
        val sameOwner = when {
            python -> local == owner || local.endsWith(".$owner") || type == "__init__" && pkg == owner
            else -> pkg == owner || local == owner || type == owner
        }
        if (declarations && !sameOwner) return null
        val names = linkedSetOf<String>()
        if (sameOwner) names += name
        if (!declarations) {
            names += query
            if (python) {
                for (m in pythonImport.findAll(code)) {
                    val (base, items, module, alias) = m.destructured
                    if (module.isNotEmpty()) {
                        if (module == owner && alias.isNotEmpty()) names += "$alias.$name"
                        continue
                    }
                    val dots = base.takeWhile { it == '.' }.length
                    val parent = if (dots == 0) "" else pkg.split('.').dropLast(dots - 1).joinToString(".")
                    val prefix = listOf(parent, base.drop(dots)).filter(String::isNotEmpty).joinToString(".")
                    for (item in items.removeSurrounding("(", ")").split(',')) {
                        val (member, asName) = binding.matchEntire(item.trim())?.destructured ?: continue
                        val label = asName.ifEmpty { member }
                        when ("$prefix.$member") {
                            query -> names += label
                            owner -> names += "$label.$name"
                        }
                    }
                }
            } else {
                for (m in jvmImport.findAll(code)) {
                    val (source, alias) = m.destructured
                    val label = alias.ifEmpty { source.substringAfterLast('.') }
                    when (source) {
                        query -> names += label
                        owner -> {
                            names += "$label.$name"
                            names += "$label::$name"
                        }
                        "$owner.*" -> names += name
                    }
                }
                names += "$owner::$name"
                if (pkg.isNotEmpty() && pkg == owner.substringBeforeLast('.', "")) {
                    val simple = owner.substringAfterLast('.')
                    names += "$simple.$name"
                    names += "$simple::$name"
                }
            }
        }
        val alternatives = names.joinToString("|") { Regex.escape(it) }
        return Regex("""(?<![.\p{L}\p{N}_$])(?:$alternatives)(?![\p{L}\p{N}_$])""")
    }

    companion object {
        val dotted = Regex("""[\p{L}_$][\p{L}\p{N}_$]*(?:\.[\p{L}_$][\p{L}\p{N}_$]*)+""")
        private val packageName = Regex("""(?m)^[ \t]*package[ \t]+([\w.]+)""")
        private val jvmImport = Regex("""(?m)^[ \t]*import[ \t]+(?:static[ \t]+)?([\w.*]+)(?:[ \t]+as[ \t]+(\w+))?""")
        private val extensionDeclaration = Regex("""\bfun[ \t]+(?:<[^>\n]+>[ \t]*)?[\w.]+(?:<[^>\n]+>)?\??\.(\w+)[ \t]*\(""")

        fun extensionOwner(code: String, symbol: String): String? {
            if (extensionDeclaration.findAll(code).none { it.groupValues[1] == symbol }) return null
            val pkg = packageName.find(code)?.groupValues?.get(1) ?: return null
            return "$pkg.$symbol"
        }

        fun receiverAliases(code: String, query: String): List<Pair<String, Regex>> =
            jvmImport.findAll(code).mapNotNull { match ->
                val (origin, alias) = match.destructured
                if (origin != query && origin.substringAfterLast('.') != query) return@mapNotNull null
                if (alias.isEmpty() && origin != query) return@mapNotNull null
                val local = alias.ifEmpty { query.substringAfterLast('.') }
                origin to Regex("""\.[ \t]*(${Regex.escape(local)})[ \t]*(?:<[^<>{}();]+>[ \t]*)?[(\{]""")
            }.toList()

        private val pythonImport = Regex("""(?m)^[ \t]*(?:from[ \t]+([\w.]+)[ \t]+import[ \t]+(\([^)]*\)|[^\n;]+)|import[ \t]+([\w.]+)(?:[ \t]+as[ \t]+(\w+))?)""")
        private val binding = Regex("""(\w+)(?:\s+as\s+(\w+))?""")
    }
}
