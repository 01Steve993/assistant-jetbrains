package dev.luke.assistant

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.*
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import javax.swing.*

internal class EditPrompts(private val project: Project, private val host: JPanel) : EditInteraction {
    private fun Stack.line(value: String, muted: Boolean = false) = row(messagePane().apply {
        text = value
        if (muted) foreground = UIUtil.getContextHelpForeground()
    }, 5)

    // Await a decision without blocking the event thread or holding an IDE read lock.
    private suspend fun <T> prompt(
        title: String, render: Stack.(CompletableDeferred<T>) -> JComponent
    ): T = withContext(Dispatchers.EDT) {
        val response = CompletableDeferred<T>()
        val content = Stack()
        val actions = content.render(response)
        val pane = JPanel(BorderLayout(0, JBUI.scale(7))).apply {
            border = JBUI.Borders.empty(8, 5, 3, 5)
            add(JLabel(title).apply { font = font.deriveFont(Font.BOLD) }, BorderLayout.NORTH)
            add(object : JBScrollPane(content) {
                init {
                    border = JBUI.Borders.empty()
                    horizontalScrollBarPolicy = HORIZONTAL_SCROLLBAR_NEVER
                }
                override fun getPreferredSize(): Dimension {
                    val available = if (host.height > 0) host.height * 2 / 3 else JBUI.scale(265)
                    return Dimension(1, minOf(maxOf(JBUI.scale(84), available), content.preferredSize.height + JBUI.scale(5)))
                }
            })
            add(actions, BorderLayout.SOUTH)
        }
        host.add(pane, BorderLayout.SOUTH)
        host.revalidate()
        host.repaint()
        try {
            response.await()
        } finally {
            host.remove(pane)
            host.revalidate()
            host.repaint()
        }
    }

    override suspend fun plan(plan: EditPlan): EditPlan = prompt("确认编辑计划") { response ->
        line(plan.reason, true)
        val steps = JBTextArea(plan.steps, 4, 12).apply {
            accessibleContext.accessibleName = "编辑计划"
            font = UIUtil.getLabelFont()
            lineWrap = true
            wrapStyleWord = true
            caretPosition = 0
            margin = JBUI.insets(5)
        }
        row(JBScrollPane(steps), 7)
        val mode = JComboBox(arrayOf(VerifyMode.BEFORE, VerifyMode.AFTER)).apply {
            selectedItem = plan.mode
            accessibleContext.accessibleName = "本次验证顺序"
        }
        row(mode, 6)
        val hint = messagePane().apply {
            foreground = UIUtil.getContextHelpForeground()
            text = "可直接调整步骤。运行命令前单独确认。"
        }
        row(hint, 4)
        strip(JButton("取消任务").apply { addActionListener { response.cancel() } },
            JButton("确认计划").apply {
                addActionListener {
                    val text = steps.text.trim()
                    if (text.length !in 1..1200) hint.text = "请输入 1 至 1200 个字符的计划。"
                    else response.complete(plan.copy(steps = text, mode = mode.selectedItem as VerifyMode))
                }
            })
    }

    override suspend fun configure(origin: String): RunCommand? = prompt("选择验证命令") { response ->
        line(origin)
        val program = JBTextField().apply {
            emptyText.text = "可执行程序，例如 python3"
            accessibleContext.accessibleName = "可执行程序"
        }
        val args = JBTextArea(4, 15).apply {
            accessibleContext.accessibleName = "命令参数，每行一个"
            font = UIUtil.getLabelFont()
            margin = JBUI.insets(4)
        }
        val cwd = JBTextField(".").apply { accessibleContext.accessibleName = "工程相对目录" }
        row(program, 7)
        line("参数每行一个。例如 -m、unittest、discover 分三行填写。", true)
        row(JBScrollPane(args), 5)
        line("工作目录，相对于项目根目录", true)
        row(cwd, 5)
        val error = messagePane()
        row(error, 3)
        strip(JButton("跳过").apply { addActionListener { response.complete(null) } },
            JButton("预览命令").apply {
                addActionListener {
                    try {
                        val command = RunCommand(program.text.trim(), args.text.lines().filter(String::isNotBlank), cwd.text.trim())
                        response.complete(command)
                    } catch (_: IllegalArgumentException) {
                        error.text = "检查程序、参数和相对路径。禁止命令拼接、重定向和密钥。"
                    }
                }
            })
    }

    override suspend fun external(preview: ExternalPreview): Boolean {
        val calling = preview.result == null
        return prompt(if (calling) "授权本机 MCP 工具" else "确认发送工具结果") { response ->
            line(preview.name)
            line(preview.address, true)
            if (calling) {
                line("工具可读取本机数据或产生其他副作用。即将发送以下参数。")
                line(preview.arguments)
            } else {
                line("这是外部工具返回的未受信任文本。确认后将用于当前任务后续请求。")
                line(preview.model.base + " · " + preview.model.model, true)
                line(checkNotNull(preview.result))
            }
            strip(JButton("拒绝").apply { addActionListener { response.complete(false) } },
                JButton(if (calling) "允许本次调用" else "发送给模型").apply {
                    addActionListener { response.complete(true) }
                })
        }
    }

    override suspend fun approve(request: RunPreview, purpose: String): RunApproval =
        prompt("确认运行 · " + request.site.label) { response ->
            line(purpose)
            row(messagePane().apply {
                font = com.intellij.util.ui.JBFont.label().asBold()
                text = request.command.display()
                accessibleContext.accessibleName = "待运行的程序和参数"
            }, 6)
            line("程序  ${request.executable}\n目录  ${request.directory}", true)
            if (request.command.kind == CheckKind.GRADLE || request.command.kind == CheckKind.MAVEN)
                line("JDK  ${request.javaHome}", true)
            line(request.scope.details + "\n快照版本  " + request.version.take(10), true)
            request.candidate?.files?.filter { it.pending.isNotEmpty() }?.forEach { f ->
                row(JButton(f.label, AllIcons.Actions.Diff).apply {
                    putClientProperty("html.disable", true)
                    horizontalAlignment = SwingConstants.LEADING
                    isContentAreaFilled = false
                    border = JBUI.Borders.empty(3, 0)
                    toolTipText = "预览待验证的代码 · ${f.label}"
                    addActionListener { preview(f) }
                }, 2)
            }
            line(if (request.site == RunSite.COPY)
                "副本仅隔离项目文件。程序仍可访问网络和外部文件，可能产生费用。"
                else "命令会在当前工程运行，可修改文件、访问网络。IDE 撤销无法还原命令的副作用。")
            val reuse = JCheckBox("本项目本次会话内信任相同测试").apply {
                toolTipText = "仅限相同参数、目录、程序及工程快照。更多菜单可撤销。"
            }
            val confirm = JCheckBox("已核对程序与副作用")
            if (request.reusable) row(reuse, 5) else row(confirm, 5)
            val run = JButton("允许运行").apply {
                isEnabled = request.reusable
                addActionListener { response.complete(if (reuse.isSelected) RunApproval.SESSION else RunApproval.ONCE) }
            }
            confirm.addActionListener { run.isEnabled = confirm.isSelected }
            strip(JButton("拒绝").apply { addActionListener { response.complete(RunApproval.DENY) } }, run)
        }

    override suspend fun save(paths: List<String>): Boolean = prompt("保存后在当前工程验证") { response ->
        line("需要保存以下文档，其中可能包含你自己的修改。")
        line(paths.joinToString("\n"))
        strip(JButton("取消").apply { addActionListener { response.complete(false) } },
            JButton("保存并继续").apply { addActionListener { response.complete(true) } })
    }

    private fun preview(file: FileChange) {
        val type = FileTypeManager.getInstance().getFileTypeByFileName(file.destination.substringAfterLast('/'))
        val factory = DiffContentFactory.getInstance()
        val diff = SimpleDiffRequest(file.label, factory.create(project, file.content(), type),
            factory.create(project, file.content(file.pending), type), "当前内容", "待验证的候选")
        diff.putUserData(DiffUserDataKeys.FORCE_READ_ONLY, true)
        DiffManager.getInstance().showDiff(project, diff)
    }
}

internal suspend fun chooseProjectRules(parent: JComponent, rules: ProjectRules): String {
    val source = rules.discover()
    if (source.isEmpty()) return "没有可用的 AGENTS.md。"
    val enabled = rules.approved.associateBy { it.path }
    val select = JCheckBox("在涉及此目录的任务中使用这份规则")
    val chosen = mutableSetOf<ProjectRule>()
    val preview = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        margin = JBUI.insets(8)
    }
    val paths = JComboBox(source.map { it.path }.toTypedArray()).apply {
        accessibleContext.accessibleName = "规则文件"
        prototypeDisplayValue = "项目路径"
    }
    fun display() {
        val item = source[paths.selectedIndex]
        select.isSelected = item in chosen
        preview.text = item.text
        preview.caretPosition = 0
    }
    source.filterTo(chosen) { enabled[it.path]?.text == it.text }
    paths.addActionListener { display() }
    select.addActionListener {
        val item = source[paths.selectedIndex]
        if (select.isSelected) chosen.add(item) else chosen.remove(item)
    }
    display()
    val content = JPanel(BorderLayout(0, JBUI.scale(7))).apply {
        add(Stack().apply {
            row(JLabel("选中的规则将按目录发送给模型，仅在本次打开项目期间生效。"))
            row(JLabel("规则无法授予程序执行权限，文件变动后需要重新确认。"), 3)
            row(paths, 8)
        }, BorderLayout.NORTH)
        add(JBScrollPane(preview).apply { preferredSize = JBUI.size(480, 290) })
        add(select, BorderLayout.SOUTH)
    }
    val result = JOptionPane.showConfirmDialog(parent, content, "CodeTwill · 项目规则",
        JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
    if (result != JOptionPane.OK_OPTION) return "项目规则未改变。"
    rules.approve(source.filter { it in chosen })
    return if (chosen.isEmpty()) "已停用项目规则。" else "已启用 ${chosen.size} 份项目规则。"
}


internal fun showResiduals(parent: JComponent, paths: List<java.nio.file.Path>) {
    val view = JBTextArea().apply {
        isEditable = false
        text = "本机临时副本可能仍在使用，请先确认任务是否已停止。未删除任何文件。\n\n" +
            paths.joinToString("\n\n")
        caretPosition = 0
        lineWrap = true
        margin = JBUI.insets(8)
    }
    JOptionPane.showMessageDialog(parent, JBScrollPane(view).apply { preferredSize = JBUI.size(500, 200) },
        "CodeTwill · 本机验证副本", JOptionPane.PLAIN_MESSAGE)
}
