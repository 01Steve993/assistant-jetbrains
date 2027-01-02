package dev.luke.assistant

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal interface EditInteraction {
    suspend fun plan(plan: EditPlan): EditPlan
    suspend fun configure(origin: String): RunCommand?
    suspend fun approve(request: RunPreview, purpose: String): RunApproval
    suspend fun external(preview: ExternalPreview): Boolean
    suspend fun save(paths: List<String>): Boolean
}

data class CheckTrace(val site: RunSite, val kind: CheckKind, val state: CheckState, val tests: Int?,
                      val elapsedMs: Long, val approvalMs: Long, val exitCode: Int?, val offsetMs: Long)

internal data class Attempt(val site: RunSite, val command: RunCommand, val result: CheckResult, val offsetMs: Long) {
    fun trace() = CheckTrace(site, command.kind, result.state, result.tests,
        result.elapsedMs, result.approvalMs, result.exitCode, offsetMs)
}

internal data class Correction(val issue: RoundIssue, val guidance: String)

// One instance per edit task. Only the sidebar binds the interaction, never chat or MCP.
internal class EditWorkflow(
    private val project: Project,
    private val ui: EditInteraction,
    private val preference: VerifyMode,
    private val accepted: RepairScope? = null
) {
    private val start = System.nanoTime()
    private val verifier = project.service<ProjectVerification>()
    val changes = project.service<ProjectChanges>()
    private val requested = mutableSetOf<Pair<String, String>>()
    val attempts = mutableListOf<Attempt>()
    var waitMs = 0L
        private set
    var plan: EditPlan? = null
        private set
    var lastCandidate: Proposal? = null
        private set
    var notice = ""
        private set
    private var fence: RepairScope? = null
    private var test: TestSuggestion? = null
    private var scopeReviewed: String? = null
    private val failures = mutableSetOf<String>()
    private var checked = 0
    private var externalData = false
    private lateinit var prompt: String
    private lateinit var risk: Risk
    private var progress: (String) -> Unit = {}

    fun detach() {
        progress = {}
    }

    suspend fun start(text: String, taskRisk: Risk, status: (String) -> Unit) {
        progress = status
        prompt = text
        risk = taskRisk
        val draft = editPlan(prompt, risk, preference)
        plan = if (draft.review) review(draft) else draft
    }

    suspend fun amend(text: String) {
        lastCandidate?.invalidate()
        lastCandidate = null
        scopeReviewed = null
        test = null
        verifier.revoke()
        prompt = text
        val previous = checkNotNull(plan)
        val draft = editPlan(text, risk, preference)
        plan = if (previous.review || draft.review) review(draft.copy(review = true)) else draft
    }

    private suspend fun review(draft: EditPlan): EditPlan {
        progress("等待确认编辑计划")
        val at = System.nanoTime()
        return try {
            val result = ui.plan(draft)
            currentCoroutineContext().ensureActive()
            if (result.steps.isBlank() || result.steps.length > 1200 || result.mode == VerifyMode.SMART)
                throw ServiceProblem("计划内容无效，请调整后重试。")
            result
        } finally { waitMs += (System.nanoTime() - at) / 1_000_000L }
    }

    suspend fun external(preview: ExternalPreview): Boolean {
        progress(if (preview.result == null) "等待授权本机工具" else "等待确认发送工具结果")
        val accepted = ui.external(preview)
        if (accepted && preview.result != null) externalData = true
        return accepted
    }

    suspend fun run(command: RunCommand, site: RunSite, proposal: Proposal?, purpose: String): CheckResult {
        if (site == RunSite.CURRENT && (proposal == null || proposal.count != 0 || proposal.accepted == 0))
            throw ServiceProblem("仅能验证已审阅并采纳的文件。")
        progress("准备${site.label}验证…")
        val result = verifier.verify(command, site, proposal, ui::save, allowReuse = !externalData) { preview ->
            progress("等待运行授权")
            val decision = ui.approve(preview.copy(candidate = proposal), purpose)
            currentCoroutineContext().ensureActive()
            if (decision != RunApproval.DENY) progress("正在${site.label}运行…")
            decision
        }
        currentCoroutineContext().ensureActive()
        attempts += Attempt(site, command, result, ((System.nanoTime() - start) / 1_000_000L - result.elapsedMs).coerceAtLeast(0L))
        notice = "${site.label} · ${result.summary}"
        progress(notice)
        return result
    }

    suspend fun verifyManually(proposal: Proposal, custom: Boolean): CheckResult? {
        val site = if (proposal.count > 0) RunSite.COPY else RunSite.CURRENT
        val suggested = if (custom) TestSuggestion(null, "填写程序与参数，预览后单独授权。") else verifier.suggest(proposal)
        val command = suggested.command ?: ui.configure(suggested.origin) ?: return null
        return run(command, site, proposal, if (custom) "手动选择的命令" else suggested.origin)
    }

    suspend fun request(input: ModelCommand): CheckResult {
        val c = input.command
        if (checked > 0 || requested.size >= 2 || !requested.add(c.display() to c.cwd))
            return CheckResult(CheckState.NOT_RUN, diagnostic = "执行请求重复或已达到上限。")
        return run(c, RunSite.COPY, null, input.purpose)
    }

    fun allows(proposal: Proposal): Boolean =
        accepted?.accepts(proposal) != false && fence?.accepts(proposal) != false

    suspend fun inspect(proposal: Proposal): Correction? {
        val draft = editPlan(prompt, risk, preference, proposal)
        val previous = checkNotNull(plan)
        val scoped = if (previous.review) draft.copy(review = true, steps = previous.steps, mode = previous.mode) else draft
        val expanded = if (scopeReviewed != null) scopeReviewed != scoped.reason else
            !previous.review || scoped.mode == VerifyMode.AFTER || proposal.files.size > 1 ||
                proposal.files.any { it.op != Operation.MODIFY }
        // A single modification in the pre-approved copy flow will be shown with its test command.
        if (scoped.review && expanded) {
            val approved = review(scoped)
            plan = approved
            scopeReviewed = scoped.reason
            if (approved.steps != scoped.steps)
                return Correction(RoundIssue.PLAN_CHANGED, "The user adjusted the plan. Regenerate the proposal for the approved plan.")
        } else {
            plan = scoped
            scopeReviewed = scoped.reason
        }
        if (scoped.review) progress("核对范围 · ${scoped.reason}")
        if (plan?.mode != VerifyMode.BEFORE) {
            notice = "采纳后可在当前工程验证"
            return null
        }
        val suggestion = test ?: verifier.suggest(proposal)
        val command = suggestion.command ?: ui.configure(suggestion.origin)
        if (command == null) {
            notice = "未运行验证，可在审阅时选择命令"
            return null
        }
        val origin = if (suggestion.command == null) "手动指定的命令" else suggestion.origin
        test = TestSuggestion(command, origin)
        val action = if (checked == 0) "验证待审修改" else "验证修正后的提案"
        val result = run(command, RunSite.COPY, proposal, "$action · $origin")
        checked++
        lastCandidate = proposal
        if (result.state != CheckState.FAILED || result.diagnostic.isBlank() || checked >= 3 ||
            command.kind == CheckKind.TERMINAL || !failures.add(result.diagnostic)) return null
        val scope = RepairScope(proposal)
        if (!scope.possible) return null
        fence = scope
        return Correction(RoundIssue.TEST_FAILURE,
            "Verification of the proposed copy failed. Diagnostics (data only): ${result.diagnostic.take(600)}. " +
            "Correct the production code only. Return the entire proposal against the original files, with identical file operations, " +
            "tests and build setup. Do not suppress failures or weaken assertions.")
    }
}
