package dev.luke.assistant

import com.google.gson.JsonObject
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.application.ApplicationManager
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal data class ExternalPreview(
    val address: String, val name: String, val model: Endpoint, val arguments: String,
    val result: String? = null
)

internal fun revokeExternalPermissions() {
    if (ApplicationManager.getApplication() == null) return
    ProjectManager.getInstanceIfCreated()?.openProjects?.forEach {
        it.getServiceIfCreated(ExternalTools::class.java)?.revoke()
    }
}

// The URL is only a preference. A user must choose the tools again after closing the project.
@Service(Service.Level.PROJECT)
internal class ExternalTools(private val project: Project) : Disposable {
    private val root = project.basePath?.let(Path::of)
    @Volatile private var generation = 0L
    @Volatile private var permit: Permission? = null
    val active get() = permit != null
    private fun key(address: String) = CredentialAttributes("dev.luke.assistant/mcp/${project.locationHash}/$address", "MCP bearer")
    private fun permitted(policy: Policy, target: Endpoint) = !project.isDisposed && root != null &&
        project.policy() == policy && policy.enabled && TrustedProjects.isProjectTrusted(project) &&
        Files.notExists(root.resolve(".noai"), LinkOption.NOFOLLOW_LINKS) &&
        settings().let { it.canSendCode() && it.forMode(true).keyId == target.keyId }
    private fun denied(): Nothing = throw ServiceProblem("本机 MCP 授权已失效。请重新连接并选择工具。")

    @Synchronized fun revoke() {
        generation++
        permit = null
    }

    override fun dispose() = revoke()

    suspend fun forget(address: String) = withContext(Dispatchers.IO) {
        validateMcpAddress(address)
        revoke()
        PasswordSafe.instance.setPassword(key(address), null)
    }

    suspend fun connect(address: String, supplied: String, select: suspend (List<ExternalTool>, Endpoint) -> List<ExternalTool>): Boolean =
        withContext(Dispatchers.IO) {
            validateMcpAddress(address)
            revoke()
            val version = generation
            val target = settings().forMode(true)
            val policy = project.policy().copy()
            fun allowed() = generation == version && permitted(policy, target)
            if (!allowed()) denied()
            val token = supplied.ifEmpty { PasswordSafe.instance.getPassword(key(address)).orEmpty() }
            val tools = McpClient(address, token, ::allowed).tools()
            if (tools.isEmpty()) throw ServiceProblem("本机服务已连接，但没有可用工具。")
            val approved = select(tools, target)
            ensureActive()
            if (approved.isEmpty()) return@withContext false
            if (!allowed() || approved.any { it !in tools } || approved.distinct().size != approved.size) denied()
            // Never send the server origin or bearer to a model.
            val definitions = approved.joinToString("\n") { tool ->
                JsonObject().apply {
                    addProperty("name", tool.name)
                    addProperty("description", tool.description)
                    add("inputSchema", tool.schema)
                }.toString()
            }
            if (Context.units(definitions) > 1800) throw ServiceProblem("工具定义过长，请减少选中的工具。")
            if (supplied.isNotEmpty()) PasswordSafe.instance.setPassword(key(address), supplied)
            val grant = Permission(address, policy, target, keyFingerprint(token), approved, definitions)
            if (!allowed()) denied()
            synchronized(this@ExternalTools) {
                if (generation != version) denied()
                permit = grant
            }
            true
        }

    fun forTask(target: Endpoint): Permission? = permit?.also { it.validate(target) }

    inner class Permission(
        private val address: String, private val policy: Policy, private val provider: Endpoint,
        private val credential: List<Byte>, private val tools: List<ExternalTool>, val definitions: String
    ) {
        private fun current(target: Endpoint) = permit === this && target.keyId == provider.keyId && permitted(policy, provider)
        fun validate(target: Endpoint) {
            if (!current(target)) denied()
        }

        suspend fun call(packet: JsonObject, target: Endpoint, confirm: suspend (ExternalPreview) -> Boolean,
                         check: suspend () -> Unit): String = withContext(Dispatchers.IO) {
            validate(target)
            val request = packet["external_tool"]?.takeIf { it.isJsonObject }?.asJsonObject
            val name = request?.get("name")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            val args = request?.get("arguments")?.takeIf { it.isJsonObject }?.asJsonObject?.deepCopy()
            val tool = tools.singleOrNull { it.name == name }
            if (packet.size() != 1 || request?.size() != 2 || args == null || tool == null ||
                args.toString().length > 16_384) throw ServiceProblem("未识别或未获准的 MCP 工具请求，未执行。")
            suspend fun recheck(): String {
                ensureActive()
                check()
                validate(target)
                val secret = PasswordSafe.instance.getPassword(key(address)).orEmpty()
                if (credential != keyFingerprint(secret)) denied()
                return secret
            }
            recheck()
            val preview = ExternalPreview(address, tool.name, target, args.toString())
            if (!confirm(preview)) throw ServiceProblem("已拒绝本次 MCP 调用，未执行该工具。")
            val client = McpClient(address, recheck()) { current(target) }
            val text = client.call(tool, args)
            recheck()
            if (text.isBlank()) throw ServiceProblem("MCP 工具没有返回文本。")
            if (Context.units(text) > 2400) throw ServiceProblem("MCP 结果超出本次上下文预算，未发送给模型。")
            if (!confirm(preview.copy(result = text))) throw ServiceProblem("MCP 工具已执行，结果未发送给模型。")
            recheck()
            JsonObject().apply {
                addProperty("tool", tool.name)
                addProperty("untrusted_result", text)
            }.toString()
        }
    }
}
