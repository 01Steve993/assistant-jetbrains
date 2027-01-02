package dev.luke.assistant

import com.google.gson.JsonElement
import com.google.gson.JsonObject

// The requested JSON is data. Only the separate tools branch may enter the IDE tool dispatcher.
internal enum class CitedJson {
    ARRAY, OBJECT;

    val instructions get() = """
Use the reply schema instead of Markdown or a title. For missing evidence use reply.tools (start and lines are null unless reading a file). If user input is indispensable use reply.clarification.
For the final answer, reply.json is a string containing exactly one valid JSON $name without fences. Put the requested data alone inside it. For ordered evaluations give raw return values in order, with exact JSON types, no call names, explanations or result wrappers. Follow the actual implementation including edge cases.
Put the separately requested citations ONLY in reply.sources as distinct project-relative path:line strings without backticks. Use the precise inspected line requested, not an import or a range.
""".trim()

    fun read(reply: JsonObject): CitedAnswer? {
        if (reply.keySet() != setOf("json", "sources")) return null
        val raw = reply["json"].takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
        val data = strictPacket(raw) ?: return null
        if (this == ARRAY && !data.isJsonArray || this == OBJECT && !data.isJsonObject) return null
        val sources = reply["sources"].takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (sources.isEmpty) return null
        val paths = sources.map {
            if (!it.isJsonPrimitive || !it.asJsonPrimitive.isString) return null
            ProjectSearch.citation.matchEntire(it.asString) ?: return null
        }
        return CitedAnswer(data, paths.distinctBy { it.value })
    }

    companion object {
        private val format = Regex("""(?i)json\s*(数组|对象|array\b|object\b)""")
        private val separate = Regex("""(?i)(?:另|单独|分开|随后|separately|outside|after(?:wards)?|followed by)[^。！？\n]{0,60}(?:引用|行号|出处|来源|cit(?:e|ation)|source|reference)""")

        fun supported(endpoint: Endpoint, info: ModelInfo?): Boolean {
            if (info != null && (info.id != endpoint.model || info.specialty != null ||
                    info.parameters?.contains("structured_outputs") == false)) return false
            return when {
                endpoint.officialOpenAI -> Catalog.supportsSchema(endpoint.model)
                endpoint.backend == Backend.OPENROUTER -> info != null && !info.publicCatalog &&
                    info.parameters?.contains("structured_outputs") == true
                else -> false
            }
        }

        fun requested(endpoint: Endpoint, prompt: String, info: ModelInfo? = null): CitedJson? {
            if (!supported(endpoint, info)) return null
            val shape = format.find(prompt)?.groupValues?.get(1) ?: return null
            if (!separate.containsMatchIn(prompt)) return null
            return if (shape == "数组" || shape.equals("array", true)) ARRAY else OBJECT
        }

        private fun fields(vararg props: Pair<String, Any>) = mapOf(
            "type" to "object", "properties" to mapOf(*props), "required" to props.map { it.first },
            "additionalProperties" to false
        )

        // An encoded document preserves user-defined fields without deriving a schema from untrusted text.
        val schema = run {
            val string = mapOf("type" to "string")
            val number = mapOf("type" to listOf("integer", "null"))
            val tool = fields("tool" to (string + ("enum" to ToolCall.names)), "query" to string,
                "start" to number, "lines" to number)
            val branches = listOf(
                fields("json" to string, "sources" to mapOf("type" to "array", "items" to string)),
                fields("tools" to mapOf("type" to "array", "items" to tool)),
                fields("clarification" to string)
            )
            mapOf("name" to "cited_json", "strict" to true,
                "schema" to fields("reply" to mapOf("anyOf" to branches)))
        }

        fun packet(text: String): JsonObject? {
            val root = strictPacket(text)?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            if (root.size() != 1) return null
            val reply = root["reply"]?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            if (reply.has("tools")) {
                if (reply.size() != 1 || !reply["tools"].isJsonArray) return null
                for (call in reply["tools"].asJsonArray) {
                    if (!call.isJsonObject) return null
                    for (field in listOf("start", "lines")) {
                        if (call.asJsonObject[field]?.isJsonNull == true) call.asJsonObject.remove(field)
                    }
                }
            }
            return reply
        }
    }
}

// All supplied references must pass the normal inspection check before any can be omitted.
internal class CitedAnswer(private val data: JsonElement, private val paths: List<MatchResult>) {
    val references = paths.joinToString(" ") { "`${it.value}`" }

    fun render(prompt: String, snapshot: (String) -> String?): String {
        val original = "$data\n$references"
        if (!data.isJsonArray || !declarationOnly.containsMatchIn(prompt) || otherLocations.containsMatchIn(prompt)) return original
        val names = call.findAll(prompt).map { it.groupValues[1] }.toList()
        val name = names.distinct().singleOrNull() ?: return original
        val symbol = Regex("""(?<![\w$])${Regex.escape(name)}(?=\s*\()""")
        val rows = paths.groupBy({ it.groupValues[1] }, { it.groupValues[2].toIntOrNull() })
        val declarations = mutableSetOf<String>()
        for ((path, starts) in rows) {
            val ext = path.substringAfterLast('.')
            val text = snapshot(path) ?: return original
            val lines = codeOnly(text, ext).lines()
            for (row in starts) {
                val line = row?.let { lines.getOrNull(it - 1) } ?: return original
                val match = symbol.find(line) ?: continue
                if (ProjectSearch.isDeclaration(line, match.range, ext)) declarations += "$path:$row"
            }
        }
        val location = declarations.singleOrNull() ?: return original
        val array = data.asJsonArray
        // Drop only an extra Markdown citation duplicated in the separate sources field.
        val duplicate = if (array.size() == names.size + 1) (0 until array.size()).singleOrNull { i ->
            val value = array[i]
            value.isJsonPrimitive && value.asJsonPrimitive.isString && paths.any { value.asString == "`${it.value}`" }
        } else null
        val values = if (duplicate == null) array else array.deepCopy().apply { remove(duplicate) }
        return "$values\n`$location`"
    }

    companion object {
        private val declarationOnly = Regex("""(?i)(?:函数|方法)的?(?:声明|定义)(?:的)?(?:相对)?(?:路径|行号)|(?:function|method) (?:declaration|definition) (?:line|location)""")
        private val otherLocations = Regex("""(?i)调用点|调用方|调用行|所有引用|所有位置|相关文件|call sites?|all references""")
        private val call = Regex("""([a-zA-Z_]\w*)\s*\(""")
    }
}
