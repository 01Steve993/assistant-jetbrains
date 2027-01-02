package dev.luke.assistant

import com.google.gson.*
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import kotlinx.coroutines.withTimeoutOrNull

internal object McpProtocol {
    val versions = listOf("2025-11-25", "2025-06-18", "2025-03-26")
    val json: Gson = GsonBuilder().setStrictness(Strictness.STRICT).serializeNulls().create()
    private val descriptions = mapOf(
        "list_files" to "List matching project paths. Optional query filters paths.",
        "search_files" to "Find files by partial relative path.",
        "search_code" to "Find a literal substring in project code.",
        "find_symbol" to "Find likely declarations of an identifier.",
        "find_references" to "Find likely usages of an identifier.",
        "read_file" to "Read a saved project's relative path in query. Lines start at 1."
    )
    private val tools = ToolCall.names.map { name ->
        val props = mutableMapOf<String, Any>("query" to mapOf("type" to "string", "maxLength" to 512))
        if (name == "read_file") {
            props["start"] = mapOf("type" to "integer", "minimum" to 1, "maximum" to 200000)
            props["lines"] = mapOf("type" to "integer", "minimum" to 1, "maximum" to 250)
        }
        val required = if (name == "list_files") emptyList() else listOf("query")
        mapOf("name" to name, "description" to descriptions.getValue(name),
            "annotations" to mapOf("readOnlyHint" to true, "openWorldHint" to false),
            "inputSchema" to mapOf("type" to "object", "properties" to props, "required" to required,
                "additionalProperties" to false))
    }

    private fun JsonObject.text(name: String) = get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    fun error(id: JsonElement?, code: Int, message: String) =
        mapOf("jsonrpc" to "2.0", "id" to id, "error" to mapOf("code" to code, "message" to message))

    suspend fun respond(project: Project, policy: Policy, raw: JsonElement): Any? {
        val request = raw.takeIf { it.isJsonObject }?.asJsonObject
        val id = request?.get("id")
        val method = request?.text("method")
        if (request?.text("jsonrpc") != "2.0" || method == null ||
            id != null && (!id.isJsonPrimitive || id.asJsonPrimitive.isBoolean)) {
            return error(null, -32600, "Invalid request")
        }
        if (id == null) return null
        fun invalid() = error(id, -32602, "Invalid parameters")
        val params = request.get("params")?.let { if (!it.isJsonObject) return invalid() else it.asJsonObject }
        val result = when (method) {
            "initialize" -> {
                val version = params?.text("protocolVersion") ?: return invalid()
                mapOf("protocolVersion" to (version.takeIf { it in versions } ?: versions.first()),
                    "capabilities" to mapOf("tools" to mapOf("listChanged" to false)),
                    "serverInfo" to mapOf("name" to "codetwill-project-search", "version" to "1.1.0"))
            }
            "ping" -> JsonObject()
            "tools/list" -> mapOf("tools" to tools)
            "tools/call" -> {
                val name = params?.text("name") ?: return invalid()
                val args = params.get("arguments")?.let { if (!it.isJsonObject) return invalid() else it.asJsonObject } ?: JsonObject()
                val allowed = if (name == "read_file") setOf("query", "start", "lines") else setOf("query")
                if (!allowed.containsAll(args.keySet()) || args.text("query") == "@current") return invalid()
                args.addProperty("tool", name)
                val call = try { ToolCall.parse(args) } catch (_: ServiceProblem) { return invalid() }
                withTimeoutOrNull(15000) { execute(project, policy, call) } ?: content("检索超时。", true)
            }
            else -> return error(id, -32601, "Method not found")
        }
        return mapOf("jsonrpc" to "2.0", "id" to id, "result" to result)
    }

    private fun content(text: String, failed: Boolean) =
        mapOf("content" to listOf(mapOf("type" to "text", "text" to text)), "isError" to failed)

    private suspend fun execute(project: Project, policy: Policy, call: ToolCall): Any {
        val search = ProjectSearch(ProjectFiles(project, policy, savedOnly = true))
        val value = try {
            search.execute(call).also { search.validateEvidence() }
        } catch (_: ServiceProblem) {
            return content("文件不可读。", true)
        }
        // Never reuse the search's cached ignore rules across the response boundary.
        val fresh = ProjectFiles(project, policy, savedOnly = true)
        val local = LocalFileSystem.getInstance()
        for (path in search.disclosed) {
            val file = local.findFileByNioFile(fresh.root.resolve(path))
            if (file == null || !fresh.allowed(file)) return content("文件已变更或被排除。", true)
        }
        return content(value, call.name == "read_file" && search.disclosed.isEmpty())
    }
}
