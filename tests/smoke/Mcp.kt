package sandbox

import com.google.gson.JsonParser
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import dev.luke.assistant.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

suspend fun mcpTest(project: Project, report: File) {
    val service = project.service<McpServer>()
    check(service.connection == null)
    val root = Path.of(System.getProperty("sandbox.project"))
    val approved = settings()
    val policy = project.policy().copy()
    val client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()
    val first = service.start()
    try {
        check(URI(first.url).host == "127.0.0.1")
        fun post(payload: String, status: Int = 200, token: String = first.token, origin: String? = null,
                 version: String = "2025-11-25"): String {
            val request = HttpRequest.newBuilder(URI(service.connection!!.url)).timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer $token").header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream").header("MCP-Protocol-Version", version)
                .apply { if (origin != null) header("Origin", origin) }
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            check(response.statusCode() == status) { "MCP expected $status, got ${response.statusCode()}" }
            check(first.token !in response.body() && "PRIVATE_FIXTURE" !in response.body())
            return response.body()
        }
        fun rpc(method: String, params: String = "{}") = JsonParser.parseString(
            post("""{"jsonrpc":"2.0","id":1,"method":"$method","params":$params}""")).asJsonObject
        fun tool(name: String, query: String, extra: String = "") =
            rpc("tools/call", """{"name":"$name","arguments":{"query":"$query"$extra}}""")
        val init = rpc("initialize", """{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"smoke","version":"1"}}""")
        check(init["result"].asJsonObject["protocolVersion"].asString == "2025-11-25")
        check(init["result"].asJsonObject["serverInfo"].asJsonObject["name"].asString == "codetwill-project-search")
        check(post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", 202).isEmpty())
        val names = rpc("tools/list")["result"].asJsonObject["tools"].asJsonArray.map { it.asJsonObject["name"].asString }
        check(names == ToolCall.names && names.size == 6)
        for ((name, query) in listOf("list_files" to "data", "search_files" to "users.py", "search_code" to "load_user",
            "find_symbol" to "UserRepository", "find_references" to "UserRepository", "read_file" to "data/users.py")) {
            val response = tool(name, query)["result"].asJsonObject
            val path = if (name == "find_references") "app/profile.py" else "data/users.py"
            check(!response["isError"].asBoolean && path in response.toString()) { "MCP $name failed" }
        }
        val row = tool("read_file", "data/users.py", ""","start":2,"lines":1""").toString()
        check("load_user" in row && "class UserRepository" !in row)
        report.appendText("PASS MCP authenticated initialization, notification, six read-only tools and line range\n")
        post("{}", 401, token = "incorrect")
        post("{}", 403, origin = "https://invalid.example")
        post("{}", 400, version = "unsupported")
        post("x".repeat(16385), 413)
        post("""{"jsonrpc":"2.0","id":1,"method":"ping","method":"tools/call"}""", 400)
        check("error" in rpc("tools/call", """{"name":"list_files","arguments":{"directory":"data"}}""").keySet())
        check("error" in rpc("tools/call", """{"name":"find_symbol","arguments":{"identifier":"UserRepository"}}""").keySet())
        check("error" in tool("run_command", "pwd").keySet())
        check("error" in tool("read_file", "@current").keySet())
        check("error" in tool("read_file", "data/users.py", ""","lines":"1"""").keySet())
        for (query in listOf("data/.env", "../outside.py")) check(tool("read_file", query)["result"].asJsonObject["isError"].asBoolean)
        val file = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(root.resolve("data/old.py")))
        val doc = withContext(Dispatchers.EDT) { checkNotNull(FileDocumentManager.getInstance().getDocument(file)) }
        val original = doc.immutableCharSequence.toString()
        fun update(value: String) = WriteCommandAction.runWriteCommandAction(project) { doc.setText(value) }
        withContext(Dispatchers.EDT) { update("# PRIVATE_FIXTURE\n$original") }
        try {
            check(tool("read_file", "data/old.py")["result"].asJsonObject["isError"].asBoolean)
            check("old.py" !in tool("search_code", "PRIVATE_FIXTURE").toString())
        } finally {
            withContext(Dispatchers.EDT) { update(original) }
        }
        project.service<ProjectSettings>().loadState(policy.copy(enabled = false))
        post("{}", 403)
        project.service<ProjectSettings>().loadState(policy)
        service<Settings>().loadState(approved.copy(dataConsent = false))
        post("{}", 403)
        service<Settings>().loadState(approved)
        val deny = Files.createFile(root.resolve(".noai"))
        try { post("{}", 403) } finally { Files.delete(deny) }
        service.stop()
        check(service.connection == null && service.start().token != first.token)
        post("{}", 401)
        report.appendText("PASS MCP authorization, origin, protocol, tool bounds, privacy, unsaved files, revocation and key rotation\n")
    } finally {
        service.stop()
        client.close()
        project.service<ProjectSettings>().loadState(policy)
        service<Settings>().loadState(approved)
    }
}
