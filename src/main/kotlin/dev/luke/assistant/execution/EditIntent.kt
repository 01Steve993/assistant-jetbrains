package dev.luke.assistant

import com.google.gson.JsonObject
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem

enum class VerifyMode(private val label: String) {
    SMART("智能选择"), BEFORE("先在副本验证"), AFTER("采纳后按需验证");
    override fun toString() = label
}

internal data class EditPlan(val review: Boolean, val mode: VerifyMode, val reason: String, val steps: String)

private val verifyIntent = Regex("""(?i)补充.{0,8}测试|单元测试|运行.{0,12}测试|执行.{0,8}命令|编译|终端|\b(?:run|add|write|fix)\b.{0,26}\btests?\b|\b(?:terminal|build|compile)\b""")
private val sensitiveChange = Regex("""(?i)auth(?!or(?!iz))|权限|鉴权|支付|登录|credential|billing|payment|permission|security|migration|transaction|password|token|login|AndroidManifest|\.gradle|pom\.xml""")

internal fun editPlan(prompt: String, risk: Risk, preference: VerifyMode, proposal: Proposal? = null): EditPlan {
    val files = proposal?.files.orEmpty()
    val reason = when {
        risk == Risk.HIGH -> "任务涉及高风险逻辑或跨文件修改"
        files.any { it.op != Operation.MODIFY } -> "涉及文件创建、移除或路径变更"
        files.size > 1 -> "需要同时修改多个文件"
        files.any { f -> sensitiveChange.containsMatchIn(f.path) || f.parts.any {
            sensitiveChange.containsMatchIn(it.replacement) || sensitiveChange.containsMatchIn(f.original.substring(it.start, it.end))
        } } -> "改动涉及敏感逻辑或构建配置"
        verifyIntent.containsMatchIn(prompt) -> "需求涉及编译、测试或命令"
        else -> null
    }
    val mode = if (preference != VerifyMode.SMART) preference else if (reason == null) VerifyMode.AFTER else VerifyMode.BEFORE
    val steps = listOf(
        if (files.isEmpty()) "定位相关实现、调用方和相邻测试" else "核对 " + files.take(3).joinToString("、") { it.label },
        if (risk == Risk.HIGH) "检查边界和调用契约，生成关联修改" else "沿用同包风格，生成必要修改",
        "核对测试范围和未验证项，交给我审阅"
    )
    val scope = buildString {
        append(reason ?: "局部修改可先审阅")
        if (files.isNotEmpty()) {
            for (file in files) {
                append("\n").append(file.label)
                if (file.group != null) append("（关联修改）")
            }
        }
    }
    return EditPlan(reason != null, mode, scope, steps.joinToString("\n"))
}

internal data class ModelCommand(val purpose: String, val command: RunCommand) {
    companion object {
        fun parse(root: JsonObject): ModelCommand {
            fun invalid(): Nothing = throw ServiceProblem("命令请求格式不安全，未执行。")
            if (root.keySet() != setOf("command")) invalid()
            val cmd = root["command"].takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
            if (cmd.keySet() != setOf("purpose", "program", "args", "cwd")) invalid()
            fun field(name: String) = cmd[name].takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: invalid()
            val purpose = field("purpose")
            if (purpose.isBlank() || purpose.length > 160 ||
                purpose.any { it.isISOControl() || it in "<>" || Character.getType(it) == Character.FORMAT.toInt() }) invalid()
            val args = cmd["args"].takeIf { it.isJsonArray }?.asJsonArray?.map {
                if (!it.isJsonPrimitive || !it.asJsonPrimitive.isString) invalid()
                it.asString
            } ?: invalid()
            return try {
                ModelCommand(purpose, RunCommand(field("program"), args, field("cwd")))
            } catch (_: IllegalArgumentException) { invalid() }
        }
    }
}

private fun FileChange.protectedFromRepair(): Boolean {
    val name = destination.substringAfterLast('/').lowercase()
    if (name.substringAfterLast('.') !in setOf("py", "java", "kt", "js", "jsx", "ts", "tsx")) return true
    val stem = name.substringBeforeLast('.')
    if (name.startsWith("test") || stem.endsWith("test") || stem.endsWith("tests") || stem.endsWith("spec") ||
        name == "conftest.py" || name.contains(".spec.") || name.contains(".test.") ||
        destination.split('/').any { segment ->
            segment.endsWith("test", ignoreCase = true) || segment.lowercase() in setOf("tests", "__tests__")
        }) return true
    return testMarkers.containsMatchIn(original) || testMarkers.containsMatchIn(content(pending))
}

private val testMarkers = Regex("""(?i)@(?:Test|Disabled|Ignore)|\b(?:assert\w*|unittest|pytest|describe|skip|xfail)\b""")

// Prior to review, retries must retain the complete operation set and all test/build inputs.
// After review, fix only accepted production files. Files with rejected parts are left alone.
internal class RepairScope private constructor(proposal: Proposal, private val after: Boolean) {
    constructor(proposal: Proposal) : this(proposal, false)

    private val original = proposal.files.associateBy { it.destination }
    private val editable = proposal.files.filter { file ->
        !file.protectedFromRepair() && file.op in setOf(Operation.MODIFY, Operation.CREATE) &&
            (!after || file.parts.all { it.decision == Decision.ACCEPTED })
    }.mapTo(mutableSetOf()) { it.destination }
    val possible get() = editable.isNotEmpty()

    fun acceptedSources(project: Project) = editable.mapNotNull { path ->
        val file = original.getValue(path).target?.file ?: project.basePath?.let {
            LocalFileSystem.getInstance().findFileByPath("$it/$path")
        }
        file?.takeIf { it.isValid }?.let(::Attachment)
    }

    fun accepts(next: Proposal): Boolean {
        if (!possible || (!after && next.files.size != original.size)) return false
        var changed = false
        for (file in next.files) {
            val prior = original[file.destination] ?: return false
            if (after) {
                if (file.destination !in editable || file.op != Operation.MODIFY || file.protectedFromRepair()) return false
                if (file.target != null && file.original != prior.content()) return false
                changed = true
            } else {
                if (file.op != prior.op || file.path != prior.path || file.group != prior.group) return false
                if (prior.content(prior.pending) != file.content(file.pending)) {
                    if (file.destination !in editable || file.protectedFromRepair()) return false
                    changed = true
                }
            }
        }
        return changed
    }

    companion object {
        fun afterReview(proposal: Proposal) = RepairScope(proposal, true)
    }
}
