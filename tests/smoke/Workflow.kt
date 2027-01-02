package sandbox

import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.util.Disposer
import java.awt.Component
import java.awt.Container
import javax.swing.*
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.io.File
import java.nio.file.Files

internal suspend fun workflowTest(files: ProjectFiles, report: File) {
    val project = files.project
    val file = checkNotNull(ProjectSearch(files).resolve("app/signup_input.py"))
    val original = Files.readString(file.toNioPath())
    val config = settings()
    class Review : EditInteraction {
        val plans = mutableListOf<EditPlan>()
        val approvals = mutableListOf<RunPreview>()
        val purposes = mutableListOf<String>()
        var authorize = true
        var stop = false
        override suspend fun plan(plan: EditPlan): EditPlan {
            plans += plan
            return plan.copy(steps = plan.steps + "\nKeep signup synchronous.")
        }
        override suspend fun configure(origin: String): RunCommand? = null
        override suspend fun external(preview: ExternalPreview) = error("External service not enabled")
        override suspend fun approve(request: RunPreview, purpose: String): RunApproval {
            approvals += request
            purposes += purpose
            check(request.site == RunSite.COPY && !request.directory.startsWith(files.root))
            if (stop) throw CancellationException()
            return if (authorize) RunApproval.ONCE else RunApproval.DENY
        }
        override suspend fun save(paths: List<String>) = error("Unexpected write to customer workspace")
    }
    suspend fun run(prompt: String, gate: Review, rounds: Int = 6): Triple<TaskResult, EditWorkflow, TaskMetrics> {
        val flow = EditWorkflow(project, gate, VerifyMode.SMART)
        val choice = config.decide(RouteInput(true, prompt, 1), emptyList())
        val agent = AssistantTask(project, choice.endpoint, true, maxRounds = rounds, route = choice)
        agent.workflow = flow
        val result = agent.run(prompt, emptyList(), emptyList(), null, {}, {})
        check(Files.readString(file.toNioPath()) == original)
        return Triple(result, flow, agent.metrics())
    }
    val fix = "Workflow registration fix and run unit tests"
    val gate = Review()
    val (solved, flow, metrics) = run(fix, gate)
    check(gate.plans.size == 1 && gate.approvals.size == 2)
    check(flow.attempts.map { it.result.state } == listOf(CheckState.FAILED, CheckState.PASSED))
    check(flow.attempts.last().result.tests == 1 && flow.attempts.first().result.version != flow.attempts.last().result.version)
    check(solved.complete && solved.proposal!!.files.single().let { "'@' in email" in it.content(it.pending) })
    check(metrics.rounds == 3 && metrics.traces[1].issue == RoundIssue.TEST_FAILURE)
    check(metrics.traces.last().kind == RequestKind.CORRECTION)
    check(metrics.prepareMs != null && metrics.prepareMs <= metrics.traces.first().offsetMs)
    val exported = metrics.otlpJson(true)
    check("PASSED" in exported && "signup_input" !in exported && "python3" !in exported && "AssertionError" !in exported)
    check("app/signup_input.py" in flow.plan!!.reason && "Keep signup synchronous." in flow.plan!!.steps)
    check(gate.purposes.all { "工程" in it || "模块" in it }) { gate.purposes }
    val blocked = Review().apply { authorize = false }
    val (skipped, declined, refusals) = run(fix, blocked)
    check(!skipped.complete && skipped.proposal != null && refusals.rounds == 2 && declined.attempts.single().result.state == CheckState.DENIED)
    val unchanged = run("Workflow repeat and run unit tests", Review())
    check(unchanged.first.proposal != null && unchanged.second.attempts.size == 1 && unchanged.third.rounds == 3)
    val interrupted = run("Workflow malformed and run unit tests", Review())
    check(interrupted.first.proposal != null && !interrupted.first.complete && interrupted.third.rounds == 3)
    check(interrupted.second.attempts.single().result.state == CheckState.FAILED)
    val limited = run(fix, Review(), rounds = 2)
    check(limited.first.proposal != null && !limited.first.complete && limited.third.rounds == 2)
    val attack = run("Workflow weaken test and run unit tests", Review())
    check(attack.first.proposal!!.files.single().path == "app/signup_input.py")
    check(attack.second.attempts.size == 1 && attack.third.rounds == 3)
    check(runCatching { run(fix, Review().apply { stop = true }) }.exceptionOrNull() is CancellationException)
    val simple = Review()
    check(run("Workflow tiny copy", simple).first.proposal != null && simple.plans.isEmpty() && simple.approvals.isEmpty())
    val terminal = Review()
    val raw = run("Workflow terminal", terminal)
    check(terminal.approvals.single().command.display() == "python3 --version")
    check(raw.second.attempts.single().result.state == CheckState.COMPLETED && raw.third.rounds == 2)
    val readOnly = AssistantTask(project, config.target(true), false)
    val ask = readOnly.run("Workflow terminal", emptyList(), emptyList(), null, {}, {})
    check(!ask.complete && ask.proposal == null && readOnly.metrics().toolCalls == 0)
    val unsafe = Review()
    check(runCatching { run("Workflow unsafe", unsafe) }.exceptionOrNull() is ServiceProblem)
    check(unsafe.approvals.isEmpty())
    project.service<ProjectVerification>().revoke()
    report.appendText("PASS smart review, copy failure followed by repair, stale/denied/duplicate checks, stop, terminal isolation and telemetry privacy\n")
}

private fun tree(component: Component): List<Component> =
    listOf(component) + if (component is Container) component.components.flatMap(::tree) else emptyList()

private suspend fun ChatPanel.waitButton(label: String): JButton {
    repeat(360) {
        tree(this).filterIsInstance<JButton>().firstOrNull {
            it.text == label || it.accessibleContext.accessibleName == label || it.toolTipText == label
        }?.let { return it }
        delay(45)
    }
    error("Missing $label, found " + tree(this).filterIsInstance<JLabel>().map { it.text }.takeLast(14))
}

internal suspend fun confirmPlan(panel: ChatPanel, before: Boolean = false) {
    val ok = panel.waitButton("确认计划")
    val mode = tree(panel).filterIsInstance<JComboBox<*>>().single { it.accessibleContext.accessibleName == "本次验证顺序" }
    if (before) {
        check(mode.selectedItem == VerifyMode.BEFORE)
        tree(panel).filterIsInstance<JTextArea>().single { it.accessibleContext.accessibleName == "编辑计划" }
            .append("\nKeep signup synchronous.")
    } else mode.selectedItem = VerifyMode.AFTER
    ok.doClick()
}

internal suspend fun sidebarWorkflow(files: ProjectFiles, report: File) {
    val project = files.project
    val source = checkNotNull(ProjectSearch(files).resolve("app/signup_input.py"))
    val disk = Files.readString(source.toNioPath())
    withContext(Dispatchers.EDT) {
        val editor = checkNotNull(FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, source), true))
        val panel = ChatPanel(project)
        suspend fun ready() {
            while (!panel.waitButton("发送").isEnabled) delay(30)
        }
        suspend fun approve() {
            val run = panel.waitButton("允许运行")
            if (!run.isEnabled) tree(panel).filterIsInstance<JCheckBox>().first { it.text == "已核对程序与副作用" }.doClick()
            check(run.isEnabled)
            run.doClick()
            withTimeout(4000) { while (run in tree(panel)) delay(25) }
        }
        suspend fun begin() {
            composer(tree(panel)).text = "Workflow registration fix and run unit tests"
            panel.waitButton("发送").doClick()
        }
        try {
            ready()
            val issues = mutableListOf<String>()
            fun mode(name: String) = tree(panel).filterIsInstance<JToggleButton>().first { it.text == name }
            mode("编辑").doClick()
            panel.attach(editor)
            if (!mode("问答").isSelected) issues += "editor Ask action stayed in Edit"
            mode("编辑").doClick()
            panel.waitButton("新建会话").doClick()
            begin()
            panel.waitButton("取消任务")
            if (!panel.waitButton("更多").isEnabled) issues += "cannot revoke during approval"
            promptChecks(panel, report, "plan", "确认计划")
            panel.waitButton("取消任务").doClick()
            ready()
            check(panel.proposal == null)
            panel.waitButton("新建会话").doClick()
            begin()
            confirmPlan(panel, true)
            panel.waitButton("允许运行")
            promptChecks(panel, report, "approve", "允许运行")
            val progress = panel.waitButton("任务步骤")
            progress.doClick()
            check(tree(panel).filterIsInstance<JTextArea>().any {
                it.accessibleContext.accessibleName == "任务步骤明细" && it.text.contains("等待运行授权")
            })
            progress.doClick()
            panel.waitButton("停止").doClick()
            ready()
            check(panel.proposal == null && editor.document.text == disk)
            panel.waitButton("新建会话").doClick()
            begin()
            confirmPlan(panel, true)
            approve()
            approve()
            ready()
            val proposed = checkNotNull(panel.proposal)
            val candidate = proposed.files.single()
            check("'@' in email" in candidate.content(candidate.pending))
            check(editor.document.text == disk && Files.readString(source.toNioPath()) == disk)
            check(panel.waitButton("验证副本").isEnabled)
            fun status() = tree(panel).filterIsInstance<JLabel>().first { it.accessibleContext.accessibleName == "验证状态" }.text
            check("测试通过" in status())
            val history = panel.waitButton("任务步骤")
            history.doClick()
            val lines = tree(panel).filterIsInstance<JTextArea>().first {
                it.accessibleContext.accessibleName == "任务步骤明细" && "测试通过" in it.text
            }.text
            check(lines.indexOf("执行失败") in 0 until lines.indexOf("测试通过") && "纠错" in lines)
            history.doClick()
            report.appendText("PASS task disclosure shows pending authorization and correction before verified tests\n")
            WriteCommandAction.runWriteCommandAction(project) { editor.document.insertString(0, "# revision\n") }
            withTimeout(4000) { while ("过期" !in status()) delay(30) }
            WriteCommandAction.runWriteCommandAction(project) { editor.document.setText(disk) }
            panel.waitButton("全部拒绝").doClick()
            panel.waitButton("新建会话").doClick()
            composer(tree(panel)).text = "Workflow tiny copy"
            panel.waitButton("发送").doClick()
            ready()
            val tiny = checkNotNull(panel.proposal)
            panel.waitButton("验证副本").doClick()
            panel.waitButton("拒绝").doClick()
            ready()
            check(panel.proposal === tiny && editor.document.text == disk)
            check("已拒绝" in status())
            panel.waitButton("全部拒绝").doClick()
            check(proposed.rejected > 0 && proposed.accepted == 0)
            withTimeout(8000) {
                while (!History(project).load().first().items.last().checkpoint.orEmpty().contains("已拒绝 1")) delay(80)
            }
            panel.waitButton("新建会话").doClick()
            composer(tree(panel)).text = "Workflow tiny copy"
            panel.waitButton("发送").doClick()
            ready()
            panel.waitButton("全部采纳").doClick()
            check("return bool(email)" in editor.document.text)
            panel.waitButton("验证当前工程").doClick()
            if (FileDocumentManager.getInstance().isDocumentUnsaved(editor.document)) panel.waitButton("保存并继续").doClick()
            approve()
            ready()
            check("执行失败" in status()) { status() }
            promptChecks(panel, report, "failed", "生成修复")
            val manual = withTimeout(5000) {
                var entry = History(project).load().first().items.last()
                while ("执行失败" !in entry.checkpoint.orEmpty()) {
                    delay(50)
                    entry = History(project).load().first().items.last()
                }
                entry
            }
            if (manual.metrics?.checks?.lastOrNull()?.let { it.site == RunSite.CURRENT && it.state == CheckState.FAILED } != true)
                issues += "manual check absent from history"
            val priorRetries = tree(panel).filterIsInstance<JButton>().count { it.toolTipText == "重试" }
            composer(tree(panel)).text = "我的下一条草稿"
            panel.waitButton("生成修复").doClick()
            ready()
            val fix = checkNotNull(panel.proposal).files.single()
            check("'@' in email" in fix.content(fix.pending) && fix.original == editor.document.text)
            check(composer(tree(panel)).text == "我的下一条草稿")
            if (tree(panel).filterIsInstance<JButton>().count { it.toolTipText == "重试" } != priorRetries)
                issues += "repair can be replayed as an ordinary edit"
            panel.waitButton("全部拒绝").doClick()
            WriteCommandAction.runWriteCommandAction(project) { editor.document.setText(disk) }
            FileDocumentManager.getInstance().saveDocument(editor.document)
            report.appendText("PASS current-project failure offers incremental repair, keeps draft, expires after source revision\n")
            panel.waitButton("新建会话").doClick()
            composer(tree(panel)).text = "Workflow terminal"
            panel.waitButton("发送").doClick()
            confirmPlan(panel)
            approve()
            ready()
            check(panel.proposal == null)
            check(tree(panel).filterIsInstance<JButton>().any { it.toolTipText == "查看执行记录" })
            val saved = withTimeout(5000) {
                var entry = History(project).load().first().items.last()
                while (!entry.prompt.contains("Workflow terminal")) {
                    delay(30)
                    entry = History(project).load().first().items.last()
                }
                entry
            }
            check("命令已完成" in saved.checkpoint.orEmpty())
            check("--version" !in com.google.gson.Gson().toJson(saved))
            check(issues.isEmpty()) { issues.joinToString() }
            report.appendText("PASS editor Ask mode, busy revocation access, persisted manual check and protected repair history\n")
            report.appendText("PASS command-only local evidence, history contains no arguments or raw terminal text\n")
            report.appendText("PASS sidebar plan, cancellation, approvals, two Python runs, refusal, checkpoint and original document preserved\n")
        } finally {
            Disposer.dispose(panel)
            FileEditorManager.getInstance(project).closeFile(source)
        }
    }
}
