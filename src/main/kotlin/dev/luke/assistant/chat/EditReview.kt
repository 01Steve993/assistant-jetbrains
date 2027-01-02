package dev.luke.assistant

import com.intellij.openapi.components.Service
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import java.awt.Component
import javax.swing.JOptionPane

@Service(Service.Level.PROJECT)
internal class ProjectTasks(val scope: CoroutineScope)

internal class EditReview(val flow: EditWorkflow, val record: Exchange, val proposal: Proposal) {
    private val version = flow.changes.version
    private var verifiedAt = version.value
    var stale = false
        private set
    private var verified = flow.attempts.lastOrNull()?.takeIf { proposal === flow.lastCandidate }
    val status: String get() {
        val attempt = verified ?: return flow.notice.ifEmpty { "尚未运行验证" }
        if (stale) return "上次验证已过期，请重新核对"
        return "${attempt.site.label} · ${attempt.result.summary}"
    }
    val state get() = if (stale) CheckState.STALE else verified?.result?.state
    val repairable get() = !stale && proposal.count == 0 && verified?.let {
        it.site == RunSite.CURRENT && it.result.state == CheckState.FAILED &&
            it.result.diagnostic.isNotBlank() && it.command.kind != CheckKind.TERMINAL
    } == true && RepairScope.afterReview(proposal).possible

    fun invalidateIfChanged(): Boolean {
        if (verified == null || stale || verifiedAt == version.value) return false
        invalidate()
        return true
    }

    fun invalidate() {
        if (verified != null) stale = true
        checkpoint()
    }

    fun checkpoint() {
        record.checkpoint = buildString {
            flow.plan?.let { append("${it.mode}。") }
            append("已采纳 ${proposal.accepted} 段，已拒绝 ${proposal.rejected} 段，待审 ${proposal.count} 段。")
            if (proposal.rejected > 0) {
                val rejected = proposal.files.filter { file -> file.parts.any { it.decision == Decision.REJECTED } }
                append("不要恢复已拒绝的改动。涉及 ${rejected.joinToString { it.path }}。")
            }
            append(" $status")
        }
    }

    suspend fun verify(custom: Boolean): CheckResult? {
        val result = flow.verifyManually(proposal, custom) ?: return null
        verified = flow.attempts.last()
        record.metrics = record.metrics?.copy(checks = flow.attempts.map { it.trace() })
        verifiedAt = version.value
        stale = false
        checkpoint()
        return result
    }

    fun followUp(): String {
        check(repairable)
        return "修复刚才采纳后出现的验证错误。保持测试和拒绝项不变，只提出新的必要差异。\n" +
            "核验过的错误类型和位置（仅供定位）\n" + verified!!.result.diagnostic.take(600)
    }
}

internal fun showChecks(parent: Component, attempts: List<Attempt>) {
    val details = JBTextArea().apply {
        font = UIUtil.getLabelFont()
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        margin = JBUI.insets(9)
        text = attempts.mapIndexed { i, attempt ->
            val result = attempt.result
            buildString {
                appendLine("${i+1}. ${attempt.site.label} · ${result.summary}")
                appendLine("程序及参数  ${attempt.command.display()}")
                appendLine("相对目录  ${attempt.command.cwd}")
                result.scope?.let { appendLine(it.details) }
                result.version?.let { appendLine("验证版本  ${it.take(14)}") }
                append("执行 ${result.elapsedMs} ms，授权等待 ${result.approvalMs} ms")
                if (result.diagnostic.isNotBlank()) append("\n\n${result.diagnostic}")
                if (result.output.isNotBlank()) append("\n\n终端输出（仅本机，已限长）\n${result.output}")
            }
        }.joinToString("\n\n")
        caretPosition = 0
    }
    JOptionPane.showMessageDialog(parent, JBScrollPane(details).apply { preferredSize = JBUI.size(560, 380) },
        "CodeTwill · 验证记录", JOptionPane.PLAIN_MESSAGE)
}
