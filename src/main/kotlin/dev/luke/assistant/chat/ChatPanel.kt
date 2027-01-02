package dev.luke.assistant

import com.intellij.openapi.Disposable
import com.intellij.ide.dnd.FileCopyPasteUtil
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.application.EDT
import com.intellij.icons.AllIcons
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.util.ui.UIUtil
import java.awt.event.*
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBFont
import kotlinx.coroutines.flow.MutableStateFlow
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.*
import com.intellij.ui.components.*
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.awt.*
import java.awt.datatransfer.Transferable
import java.nio.file.Path
import javax.swing.*
import javax.swing.text.DefaultStyledDocument
import javax.swing.text.StyledDocument

class ChatFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = ChatPanel(project)
        val tab = ContentFactory.getInstance().createContent(panel, "", false)
        tab.setDisposer(panel)
        toolWindow.contentManager.addContent(tab)
    }
}

class AskSelection : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val tool = ToolWindowManager.getInstance(project).getToolWindow("CodeTwill") ?: return
        tool.activate {
            (tool.contentManager.getContent(0)?.component as? ChatPanel)?.attach(editor)
        }
    }
}

class EditFiles : AnAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT
    override fun update(e: AnActionEvent) {
        val files = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)
        e.presentation.isEnabledAndVisible = e.project != null && !files.isNullOrEmpty() && files.all { !it.isDirectory }
    }
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val files = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)?.toList() ?: return
        val tool = ToolWindowManager.getInstance(project).getToolWindow("CodeTwill") ?: return
        tool.activate {
            (tool.contentManager.getContent(0)?.component as? ChatPanel)?.selectEditable(files)
        }
    }
}


class ChatPanel(private val project: Project) : JPanel(BorderLayout(0, 6)), Disposable {
    private val scope = CoroutineScope(SupervisorJob(project.service<ProjectTasks>().scope.coroutineContext[Job]) + Dispatchers.EDT)
    private val history = History(project)
    private val lock = Mutex()
    private val sessions = mutableListOf<Conversation>()
    private var session = Conversation()
    private var task: Job? = null
    private var control: TaskControl? = null
    private var amended: (() -> Unit)? = null
    private var interrupted: Exchange? = null
    private val queues = mutableMapOf<String, TaskQueue>()
    private var ready = false
    private data class Draft(val document: StyledDocument, val attachments: List<Attachment>, val uploads: List<PastedFile>)
    private val drafts = mutableMapOf<String, Draft>()
    private val attachments = mutableListOf<Attachment>()
    private val uploads = mutableListOf<PastedFile>()
    private val pasteLock = Mutex()
    private var focused: VirtualFile? = null
    private var focusCheck: Job? = null
    private var pendingFiles = emptyList<VirtualFile>()
    private var pendingEditor: Editor? = null
    private val reviews = mutableMapOf<String, ReviewFile>()
    private val flows = mutableMapOf<String, EditReview>()
    val proposal get() = reviews[session.id]?.proposal
    private val timeline = Stack().apply { border = JBUI.Borders.empty(6, 5, 12, 5) }
    private val transcript = TranscriptScroll(timeline)
    private var lastTurnStart = 0
    private val chips = Stack()
    private val input = Composer(project, ::copiedSelection, ::pasteAttachments, ::jump)
    private val inputScroll = JBScrollPane(input).apply {
        border = JBUI.Borders.empty()
        isOpaque = false
        viewport.isOpaque = false
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }
    private val status = JLabel().apply { foreground = UIUtil.getContextHelpForeground() }
    private val modes = ModeTabs(::selectMode)
    private val models = ModelPicker(false).apply { refresh.isVisible = false }
    private val effort = EffortPicker { level ->
        service<Settings>().loadState(settings().withEffort(level, session.editing, models.selected))
        notice("思考深度 · " + level.label + if (task == null) "" else "（下次发送生效）")
    }
    private val filesPanel = Stack()
    private val title = JLabel().apply {
        putClientProperty("html.disable", true)
        accessibleContext.accessibleName = "会话标题"
        font = font.deriveFont(Font.BOLD, font.size2D + JBUI.scale(3))
    }
    private val setup = QuickSetup(scope) { updateModel(); notice(it) }
    private val center = JPanel(BorderLayout())
    private val conversationHost = object : JPanel(BorderLayout()) {
        init { add(center) }

        override fun doLayout() {
            super.doLayout()
            val prompt = (layout as BorderLayout).getLayoutComponent(BorderLayout.SOUTH) ?: return
            val needed = timeline.preferredSize.height + JBUI.scale(6)
            if (needed < center.height) {
                center.setSize(width, needed)
                prompt.setLocation(0, needed)
            }
        }
    }
    private val prompts = EditPrompts(project, conversationHost)
    private val send = object : JButton() {
        override fun isDefaultButton() = isEnabled && task == null && input.document.length > 0
    }.apply {
        margin = JBUI.emptyInsets()
        preferredSize = JBUI.size(30,28)
        addActionListener { if (task != null) task?.cancel() else start() }
    }
    private val add = iconButton("新建会话", AllIcons.General.Add) {
        if (session.items.isNotEmpty()) switch(Conversation(editing = session.editing))
    }
    private val past = iconButton("会话历史", AllIcons.General.History) { showHistory() }
    private fun showHistory() {
        val pop = JPopupMenu()
        for (item in sessions.filter { it.editing == session.editing }) pop.add(JRadioButtonMenuItem(" $item", item === session).apply {
            addActionListener { switch(item) }
        })
        pop.show(past, 0, past.height)
    }
    private val configure = iconButton("设置", AllIcons.General.GearPlain) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, SettingsPage::class.java)
        updateModel()
    }
    private val more = iconButton("更多", AllIcons.Actions.MoreHorizontal) { showMore() }
    private fun showMore() {
        val popup = JPopupMenu()
        val tools = project.getServiceIfCreated(ExternalTools::class.java)
        if (tools?.active == true) popup.add("断开外部 MCP 工具").addActionListener {
            tools.revoke()
            if (session.editing) task?.cancel()
            notice("已撤销本项目的外部 MCP 授权。")
        }
        val revoke = JMenuItem("撤销测试授权").apply {
            addActionListener {
                project.service<ProjectVerification>().revoke()
                task?.cancel()
                notice("已撤销此项目的测试授权。")
            }
        }
        if (task != null) {
            revoke.text = "撤销测试授权并停止任务"
            popup.add(revoke)
            popup.show(more, 0, more.height)
            return
        }
        popup.add("刷新模型列表").addActionListener { models.refresh.doClick() }
        val config = settings()
        val endpoint = config.forMode(session.editing)
        if (endpoint.backend == Backend.OPENROUTER) {
            popup.add("测试模型响应…").addActionListener { models.verify.doClick() }
        }
        if (session.editing && endpoint.base in config.editModels) {
            popup.add("编辑沿用问答模型与思考深度").addActionListener {
                val current = settings()
                service<Settings>().loadState(current.copy(editModels = current.editModels - endpoint.base))
            }
        }
        if (endpoint.model.isNotBlank() && endpoint.model != AUTO_MODEL &&
            (endpoint.backend != Backend.OPENROUTER || models.id == endpoint.model)) {
            popup.add("当前模型上下文长度…").addActionListener {
                val entry = JOptionPane.showInputDialog(this, "${endpoint.model} 的上下文长度（Token，含回复预留）\n长会话自动摘要可能产生模型费用。",
                    config.window(endpoint)) ?: return@addActionListener
                val size = entry.trim().toIntOrNull()
                if (size == null || size !in Context.windowLimits) notice("上下文长度应在 ${Context.windowLimits} 之间。")
                else service<Settings>().loadState(settings().withWindow(endpoint, size))
            }
            popup.add("自定义模型单价…").addActionListener { showPrices(this, endpoint) }
        }
        popup.addSeparator()
        val rules = project.service<ProjectRules>()
        popup.add("项目规则…").addActionListener {
            scope.launch {
                try { notice(chooseProjectRules(this@ChatPanel, rules)) }
                catch (ex: CancellationException) { throw ex }
                catch (ex: Exception) { notice(problem(ex)) }
            }
        }
        if (rules.approved.isNotEmpty()) popup.add("停用项目规则").addActionListener {
            rules.clear()
            notice("已停用项目规则。")
        }
        popup.add(revoke)
        popup.add("检查验证副本…").addActionListener {
            scope.launch {
                try {
                    val directories = withContext(Dispatchers.IO) { project.service<ProjectVerification>().residuals() }
                    if (directories.isEmpty()) notice("未发现验证副本。")
                    else showResiduals(this@ChatPanel, directories)
                } catch (ex: CancellationException) { throw ex }
                catch (ex: Exception) { notice(problem(ex)) }
            }
        }
        popup.add("只读 MCP 服务…").addActionListener { showMcpDialog(project, this, scope) }
        popup.add("连接外部 MCP 工具…").addActionListener {
            task = scope.launch(start = CoroutineStart.LAZY) {
                busy(true)
                try { notice(chooseExternalTools(project, this@ChatPanel)) }
                catch (ex: CancellationException) { throw ex }
                catch (ex: Exception) { notice(problem(ex)) }
                finally { task = null; busy(false) }
            }
            task?.start()
        }
        popup.add("补全状态").addActionListener {
            JOptionPane.showMessageDialog(this, project.service<InlineState>().last + "\n\n" +
                service<PredictionUsage>().summary(), "补全与下一处编辑", JOptionPane.INFORMATION_MESSAGE)
        }
        popup.add("删除会话…").addActionListener { deleteSession() }
        popup.show(more,0,more.height)
    }
    private val attach = iconButton("添加上下文", AllIcons.Actions.Attach) { chooseFiles() }
    private val mention = JButton("@").apply {
        isContentAreaFilled = false
        preferredSize = JBUI.size(24,26)
        border = JBUI.Borders.empty(3,3)
        toolTipText = "搜索文件和代码符号"
        accessibleContext.accessibleName = toolTipText
        addActionListener { search() }
    }
    private val footer = JPanel(BorderLayout(0, 5))
    private val liveCost = JLabel().apply {
        foreground = UIUtil.getContextHelpForeground()
        font = JBFont.small()
        accessibleContext.accessibleName = "进行中的请求和费用"
    }
    private fun taskButton(name: String, hint: String, action: () -> Unit) = object : JButton(name) {
        override fun getPreferredSize(): Dimension {
            val metrics = getFontMetrics(font)
            return Dimension(metrics.stringWidth(text) + JBUI.scale(12), metrics.height + JBUI.scale(8))
        }
    }.apply {
        isContentAreaFilled = false
        foreground = JBUI.CurrentTheme.Link.Foreground.ENABLED
        font = JBFont.small()
        border = JBUI.Borders.empty(4, 3)
        toolTipText = hint
        accessibleContext.accessibleName = name
        addActionListener { if (!composing) action() }
    }
    private val amend = taskButton("补充本轮", "更新当前要求，旧回复作废。已发请求仍可能计费。Alt + Enter", ::supplement)
    private val enqueue = taskButton("排队", "Enter 排队。仅在本轮成功、没有待审文件且上下文未变化时自动发送", ::queue)
    private val restore = taskButton("取回", "取回队首到输入框，暂停自动发送", ::restoreQueued)
    private val taskActions = strip(amend, enqueue, restore)
    private val taskToolbar = JPanel(BorderLayout()).apply {
        isOpaque = false
        isVisible = false
        add(liveCost)
        add(taskActions, BorderLayout.EAST)
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = fitTaskControls()
        })
    }
    private val chipScroll = JBScrollPane(chips).apply {
        border = JBUI.Borders.empty()
        isVisible = false
        isOpaque = false
        viewport.isOpaque = false
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    }
    private var composing = false

    init {
        border = JBUI.Borders.empty(3, 9, 8, 9)
        add(JPanel(BorderLayout(0, JBUI.scale(12))).apply {
            border = JBUI.Borders.empty(1, 5, 6, 0)
            add(modes, BorderLayout.WEST)
            add(strip(add, past, configure, more), BorderLayout.EAST)
            add(title, BorderLayout.SOUTH)
        }, BorderLayout.NORTH)
        add(conversationHost)
        val composer = RoundedPanel(12) { UIUtil.getTextFieldBackground() }.apply {
            border = JBUI.Borders.empty(6)
            stroke = UIUtil.getBoundsColor()
            input.addFocusListener(object : FocusAdapter() {
                override fun focusGained(e: FocusEvent) { stroke = JBUI.CurrentTheme.Link.Foreground.ENABLED; repaint() }
                override fun focusLost(e: FocusEvent) { stroke = UIUtil.getBoundsColor(); repaint() }
            })
            add(chipScroll, BorderLayout.NORTH)
            add(JPanel(BorderLayout()).apply {
                isOpaque = false
                add(inputScroll)
                add(strip(attach, mention), BorderLayout.EAST)
            })
            add(JPanel(BorderLayout(3,0)).apply {
                isOpaque = false
                add(models.apply { isOpaque = false })
                add(JPanel(BorderLayout(3,0)).apply {
                    isOpaque = false
                    add(effort)
                    add(send, BorderLayout.EAST)
                }, BorderLayout.EAST)
            }, BorderLayout.SOUTH)
        }
        footer.add(JPanel(BorderLayout()).apply {
            add(filesPanel)
            add(taskToolbar, BorderLayout.SOUTH)
        }, BorderLayout.NORTH)
        footer.add(composer)
        footer.add(status, BorderLayout.SOUTH)
        add(footer, BorderLayout.SOUTH)
        input.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = sizeInput()
        })
        input.addInputMethodListener(object : InputMethodListener {
            override fun caretPositionChanged(event: InputMethodEvent) {}
            override fun inputMethodTextChanged(event: InputMethodEvent) {
                composing = (event.text?.endIndex ?: 0) > event.committedCharacterCount
            }
        })
        fun key(k: KeyStroke, id: String, action: () -> Unit) {
            input.inputMap.put(k, id)
            input.actionMap.put(id, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) { if (!composing) action() }
            })
        }
        for (mask in listOf(0,KeyEvent.CTRL_DOWN_MASK,KeyEvent.META_DOWN_MASK))
            key(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, mask),"send") {
                if (task == null) start() else if (control != null) queue()
            }
        key(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, KeyEvent.ALT_DOWN_MASK), "supplement") { supplement() }
        key(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER,KeyEvent.SHIFT_DOWN_MASK),"newline") { input.replaceSelection("\n") }
        for (mask in listOf(KeyEvent.CTRL_DOWN_MASK, KeyEvent.META_DOWN_MASK))
            key(KeyStroke.getKeyStroke(KeyEvent.VK_V, mask), "paste") { input.paste() }
        key(KeyStroke.getKeyStroke('@'),"mention") {
            if (input.caretPosition == 0 || input.text[input.caretPosition - 1].isWhitespace()) search()
            else input.replaceSelection("@")
        }
        models.refresh.addActionListener { models.load(scope, settings().forMode(session.editing), force = true) }
        models.verify.addActionListener {
            models.verifyModels(scope, settings().forMode(session.editing), null) { models.refresh.doClick() }
        }
        models.status = { if (task == null) notice(it) }
        models.onSelectionChanged = { effort.reset(settings().forMode(session.editing), models.selected) }
        models.onPick = { id ->
            val c = settings()
            service<Settings>().loadState(c.withModel(id, session.editing))
            val selected = if (id == AUTO_MODEL) "自动 · 根据任务和附件选择可用模型"
                else (if (session.editing) "编辑模型 · " else "问答模型 · ") + id
            notice(selected + if (task == null) "" else "（下次发送生效）")
        }
        if (!project.isDefault) {
            scope.launch {
                project.service<ProjectChanges>().version.collect {
                    var dirty = false
                    for (review in flows.values) if (review.invalidateIfChanged()) dirty = true
                    if (dirty) {
                        refreshReview()
                        persist()
                    }
                }
            }
            project.messageBus.connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER,
                object : FileEditorManagerListener {
                    override fun selectionChanged(event: FileEditorManagerEvent) = updateCurrent()
                })
        }
        busy(true)
        scope.launch {
            val error = try { sessions += history.load(); false }
                catch (ex: CancellationException) { throw ex } catch (_: Exception) { true }
            ready = true
            switch(sessions.firstOrNull() ?: session)
            updateModel()
            pendingEditor?.let { attach(it) }; pendingEditor = null
            selectEditable(pendingFiles); pendingFiles = emptyList()
            if (error) notice("未能读取本地历史。")
            launch {
                Keys.openRouterChanges.collect {
                    if (settings().chat.backend == Backend.OPENROUTER) updateModel(refresh = true)
                }
            }
            var previous = settings()
            service<Settings>().updates.collect { current ->
                if (previous.dataConsent && !current.dataConsent) task?.cancel()
                val endpoint = current.forMode(session.editing)
                if (previous.dataConsent != current.dataConsent || previous.configured != current.configured ||
                    previous.chat.backend != current.chat.backend ||
                    previous.chat.address != current.chat.address || models.id != endpoint.model) updateModel()
                else if (previous.forMode(session.editing) != endpoint) effort.reset(endpoint, models.selected)
                previous = current
            }
        }
    }
    private var inputUpdatePending = false
    private fun inputChanged() {
        if (inputUpdatePending) return
        inputUpdatePending = true
        SwingUtilities.invokeLater {
            inputUpdatePending = false
            input.refreshReferences()
            sizeInput()
        }
    }
    private fun sizeInput() {
        send.repaint()
        val line = input.getFontMetrics(input.font).height
        val padding = input.insets.top + input.insets.bottom
        val height = (input.preferredSize.height - padding).coerceIn(2 * line, 8 * line) + padding
        if (inputScroll.preferredSize.height != height) {
            inputScroll.preferredSize = Dimension(1, height)
            inputScroll.parent.revalidate()
        }
    }
    private fun updateHint() {
        input.hint = when {
            control != null -> "Enter 排队，Alt + Enter 补充本轮…"
            session.editing -> "描述要修改的功能，自动查找相关文件…"
            else -> "询问项目，或用 @ 引用文件…"
        }
    }
    private fun updateModel(refresh: Boolean = false) {
        val c = settings()
        center.removeAll()
        center.add(if (c.configured) transcript else JBScrollPane(setup).apply {
            border = JBUI.Borders.empty()
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        })
        if (c.configured && !c.dataConsent) {
            center.add(JPanel(BorderLayout()).apply {
                border = JBUI.Borders.empty(8)
                add(dataNotice(c.enabled))
                add(JButton("查看服务与发送授权…").apply {
                    addActionListener { configure.doClick() }
                }, BorderLayout.SOUTH)
            }, BorderLayout.SOUTH)
        }
        footer.isVisible = c.canSendCode()
        modes.isVisible = c.configured
        showTitle()
        val endpoint = c.forMode(session.editing)
        models.reset(if (endpoint.backend == Backend.OPENROUTER) "" else endpoint.model)
        effort.reset(endpoint, models.selected)
        if (c.configured) setup.clear()
        if (c.canSendCode()) models.load(scope, endpoint, force = refresh)
        updateCurrent()
        center.revalidate(); center.repaint()
    }
    private fun notice(message: String) {
        status.text = " " + message
        status.toolTipText = status.text
        status.preferredSize = Dimension(1, status.preferredSize.height)
        if (!settings().configured) title.text = " " + message
    }
    private fun busy(working: Boolean) {
        listOf(add,past,configure,attach,mention).forEach { it.isEnabled = !working }
        more.isEnabled = ready
        modes.components.forEach { it.isEnabled = !working }
        val stop = working && ready
        send.text = if (stop) "■" else "↑"
        send.accessibleContext.accessibleName = if (stop) "停止" else "发送"
        send.toolTipText = if (stop) "停止生成" else "Enter 发送，Shift + Enter 换行"
        send.isEnabled = ready
        taskControls()
    }
    private fun taskControls() {
        val queue = queues[session.id]
        val n = queue?.size ?: 0
        val working = control != null
        taskToolbar.isVisible = working || n > 0
        amend.isVisible = working
        amend.isEnabled = control?.accepting == true
        enqueue.isVisible = working
        restore.isVisible = n > 0
        if (n > 0) restore.text = "取回 ($n)"
        if (!working) liveCost.text = if (n > 0) "排队已暂停" else ""
        fitTaskControls()
        updateHint()
    }
    private fun fitTaskControls() {
        if (!taskToolbar.isVisible || taskToolbar.width == 0) return
        val narrow = liveCost.preferredSize.width + taskActions.preferredSize.width > taskToolbar.width
        val slot = if (narrow) BorderLayout.NORTH else BorderLayout.CENTER
        if ((taskToolbar.layout as BorderLayout).getConstraints(liveCost) == slot) return
        taskToolbar.add(liveCost, slot)
        taskToolbar.revalidate()
    }
    private fun supplement() {
        val current = control ?: return
        val (text, links) = input.question()
        if (text.isEmpty()) return notice("请输入要补充的要求。")
        if (links.isNotEmpty()) return notice("本轮只支持补充文字。带引用的消息可以排队。")
        if (!current.offer(text)) return notice("当前步骤已锁定，文字已保留，可排队发送。")
        input.text = ""
        amended?.invoke()
        notice("已收到补充。旧回复作废，等待下一轮。")
    }
    private fun queue() {
        if (control == null || !settings().canSendCode()) return
        val (text, links) = input.question()
        if (text.isBlank()) return notice("请输入要排队的内容。")
        val pending = queues.getOrPut(session.id) { TaskQueue() }
        pending.add(QueuedPrompt(text, links, editorFile(), attachments.toList(),
            settings().forMode(session.editing), project.policy().copy(), Keys.revision, input.styledDocument))
        input.styledDocument = DefaultStyledDocument().apply { onChange(::inputChanged) }
        sizeInput()
        taskControls()
        notice("已排队 ${pending.size} 条。粘贴的文件和图片不会重复发送。")
    }
    private fun restoreQueued() {
        val queue = queues[session.id] ?: return
        if (input.document.length > 0) return notice("请先处理输入框中的草稿。")
        queue.pause()
        val next = queue.removeFirst()
        input.styledDocument = next.draft
        input.caretPosition = input.document.length
        sizeInput()
        input.requestFocusInWindow()
        taskControls()
        notice("已取回消息，请检查当前文件和附件再发送。")
    }
    private fun advanceQueue(succeeded: Boolean) {
        val queue = queues[session.id] ?: return
        val next = queue.head ?: return
        if (!queue.ready) return
        if (succeeded && proposal == null && settings().canSendCode() && next.endpoint == settings().forMode(session.editing) &&
            next.credentials == Keys.revision && next.policy == project.policy() && next.current == editorFile() &&
            next.pins == attachments && next.valid()) {
            start(queued = next)
            if (task != null) {
                queue.removeFirst()
                taskControls()
                return
            }
        }
        queue.pause()
        taskControls()
        notice("排队已暂停，请先核对上轮结果或当前上下文。")
    }
    private fun persist() {
        scope.launch {
            try {
                lock.withLock {
                    val pending = interrupted
                    history.save(if (pending == null) sessions else sessions.map {
                        if (it === session) it.interrupted(pending) else it
                    })
                }
            }
            catch (ex: CancellationException) { throw ex }
            catch (_: Exception) { notice("无法保存历史。") }
        }
    }
    private fun clearReview() {
        flows.remove(session.id)
        val tab = reviews.remove(session.id) ?: return
        tab.proposal.invalidate()
        FileEditorManager.getInstance(project).closeFile(tab)
    }
    private fun deleteSession() {
        if (session.items.isNotEmpty() && JOptionPane.showConfirmDialog(this,"删除此会话和本地记录？",
                "CodeTwill",JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return
        clearReview()
        queues.remove(session.id)
        sessions.remove(session)
        switch(latest(session.editing)); persist()
    }
    private fun latest(edit: Boolean) = sessions.firstOrNull { it.editing == edit } ?: Conversation(editing = edit)
    private fun selectMode(edit: Boolean) {
        if (!ready || task != null || session.editing == edit) return
        switch(latest(edit))
    }
    private fun showTitle() {
        title.text = if (settings().configured) session.title.orEmpty() else "连接模型服务"
        title.toolTipText = title.text
        title.isVisible = title.text.isNotBlank()
    }
    private fun switch(item: Conversation) {
        if (session in sessions) {
            if (item === session) return
            if (input.document.length > 0 || attachments.isNotEmpty() || uploads.isNotEmpty())
                drafts[session.id] = Draft(input.styledDocument, attachments.toList(), uploads.toList())
        }
        transcript.stopFollowing()
        sessions.remove(item)
        sessions.add(0, item)
        val changedMode = session.editing != item.editing
        if (session.id != item.id) project.getServiceIfCreated(ProjectVerification::class.java)?.revoke()
        session = item
        if (changedMode) updateModel()
        val draft = drafts.remove(item.id)
        input.styledDocument = draft?.document ?: DefaultStyledDocument().apply {
            onChange(::inputChanged)
        }
        input.caretPosition = input.document.length
        sizeInput()
        modes.select(item.editing)
        attachments.clear()
        attachments.addAll(draft?.attachments.orEmpty())
        uploads.clear()
        uploads.addAll(draft?.uploads.orEmpty())
        refreshChips(); updateHint(); render(); refreshReview(); busy(false)
        notice(if (settings().configured) "按需检索项目 · @ 添加上下文" else "连接模型服务")
    }

    private fun chooseFiles() {
        val menu = JPopupMenu()
        menu.add("当前文件或选区").addActionListener {
            FileEditorManager.getInstance(project).selectedTextEditor?.let { addEditor(it) } ?: notice("请先打开文件。")
        }
        menu.add("添加项目文件…").addActionListener {
            val root = project.basePath?.let { LocalFileSystem.getInstance().findFileByPath(it) }
            val descriptor = FileChooserDescriptorFactory.multiFiles().withTitle("添加上下文")
            if (root != null) descriptor.withRoots(root)
            FileChooser.chooseFiles(descriptor, project, root).forEach { addRef(Attachment(it)) }
        }
        menu.show(attach,0,-menu.preferredSize.height)
    }
    private fun search() {
        if (task != null) return
        chooseContext(project,input) { hit ->
            if (hit.excerpt.isEmpty()) addRef(Attachment(hit.file))
            else {
                val doc = FileDocumentManager.getInstance().getDocument(hit.file) ?: return@chooseContext
                val start = doc.getLineStartOffset((hit.line - 4).coerceIn(0, doc.lineCount - 1))
                val end = doc.getLineEndOffset((hit.line + 50).coerceAtMost(doc.lineCount - 1))
                if (end > start) addRef(Attachment.selection(hit.file, doc, start, end))
            }
        }
    }
    private fun copiedSelection(text: String, origin: SourceOrigin?): CodeReference? {
        if (project.basePath == null || !project.policy().enabled || text.isBlank()) return null
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        val doc = if (origin != null) {
            if (origin.project.get() !== project) return null
            origin.document.get()?.takeIf { it.modificationStamp == origin.stamp } ?: return null
        } else editor?.document ?: return null
        val file = FileDocumentManager.getInstance().getFile(doc) ?: return null
        if (!file.isValid || !file.isInLocalFileSystem || doc.textLength > 200000) return null
        val content = doc.immutableCharSequence
        val start: Int
        val end: Int
        if (origin != null) {
            start = origin.start
            end = origin.end
            if (start < 0 || end > content.length || end <= start || content.subSequence(start, end).toString() != text) return null
            if (!com.intellij.openapi.roots.ProjectFileIndex.getInstance(project).isInContent(file) ||
                !Privacy(java.nio.file.Path.of(project.basePath!!), project.policy().exclusions).allows(file.toNioPath())) return null
        } else {
            if (file != focused || editor == null || editor.caretModel.caretCount != 1) return null
            val selection = editor.selectionModel
            if (selection.hasSelection() && selection.selectedText == text) {
                start = selection.selectionStart
                end = selection.selectionEnd
            } else {
                // Some system clipboards only keep text. Never guess between duplicate fragments.
                if (text.trim().length < 8) return null
                start = content.indexOf(text)
                if (start < 0 || start != content.lastIndexOf(text)) return null
                end = start + text.length
                if ('\n' !in text && (start != doc.getLineStartOffset(doc.getLineNumber(start)) ||
                    end != doc.getLineEndOffset(doc.getLineNumber(end)))) return null
            }
        }
        return CodeReference(ProjectFiles(project, project.policy()).relative(file), Attachment.selection(file, doc, start, end))
    }
    fun attach(editor: Editor) {
        if (!ready) { pendingEditor = editor; pendingFiles = emptyList(); return }
        if (task != null) return notice("请先停止当前任务，再切换到问答。")
        if (editor.isDisposed) return
        selectMode(false)
        addEditor(editor)
    }
    private fun addEditor(editor: Editor) {
        if (editor.isDisposed) return
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return notice("文件尚未保存。")
        val m = editor.selectionModel
        addRef(if (m.hasSelection()) Attachment.selection(file, editor.document, m.selectionStart, m.selectionEnd)
            else Attachment(file))
    }
    fun selectEditable(chosen: List<VirtualFile>) {
        if (chosen.isEmpty() || task != null) return
        if (!ready) { pendingFiles = chosen; pendingEditor = null; return }
        selectMode(true)
        chosen.forEach { addRef(Attachment(it)) }
    }

    private fun pasteAttachments(data: Transferable) {
        if (!ready || task != null) return notice("请等待当前请求结束后再添加附件。")
        val document = input.document
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            pasteLock.withLock {
                if (input.document !== document) return@withLock
                notice("正在读取附件…")
                try {
                    val (incoming, media) = readAttachments(data) ?: return@withLock
                    if (input.document !== document) return@withLock
                    val refs = attachments.filterNot { old -> incoming.any { it.file == old.file } } + incoming
                    val extra = uploads.filterNot { old -> old.path != null && media.any { it.path == old.path } } + media
                    if (refs.size + extra.size > 12) throw ServiceProblem("一次最多添加 12 项上下文。")
                    if (extra.count { it.png != null } > MAX_IMAGES) throw ServiceProblem("一次最多添加 $MAX_IMAGES 张图片。")
                    if (extra.sumOf { it.png?.size ?: 0 } > MAX_IMAGE_BYTES) throw ServiceProblem("图片合计超过 12 MiB，请减少图片。")
                    attachments.clear()
                    attachments.addAll(refs)
                    uploads.clear()
                    uploads.addAll(extra)
                    refreshChips()
                    SwingUtilities.invokeLater {
                        if (input.document === document) chips.components.lastOrNull()?.let { chips.scrollRectToVisible(it.bounds) }
                    }
                    notice(when {
                        media.none { it.png != null } -> "已添加文件"
                        models.acceptsImages == false -> "当前模型不支持图片，请切换到视觉模型。"
                        else -> "已添加图片 · 点击缩略图预览"
                    })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (input.document === document) notice(if (e is ServiceProblem) problem(e) else "附件读取失败，请检查格式或文件权限。")
                }
            }
        }
    }

    private suspend fun readAttachments(data: Transferable): Pair<List<Attachment>, List<PastedFile>>? {
        if (!FileCopyPasteUtil.isFileListFlavorAvailable(data.transferDataFlavors)) {
            val name = generateSequence(1) { it + 1 }.map { "剪贴板图片 $it" }.first { label -> uploads.none { it.name == label } }
            val item = withContext(Dispatchers.IO) { clipboardImage(data, name) }
            return emptyList<Attachment>() to listOf(item)
        }
        val paths = FileCopyPasteUtil.getFiles(data).orEmpty().distinct()
        if (paths.isEmpty() || paths.any { !it.isAbsolute || it.fileName == null || it != it.normalize() ||
                it.toString().any(Char::isISOControl) }) throw ServiceProblem("无法识别本地文件，请重新复制。")
        if (paths.size > 12) throw ServiceProblem("一次最多添加 12 项上下文。")
        val root = Path.of(project.basePath ?: throw ServiceProblem("请先打开本地项目。"))
        val external = paths.filterNot { it.startsWith(root) }
        if (external.isNotEmpty() && !confirmExternal(external)) {
            notice("已取消添加文件。")
            return null
        }
        val policy = project.policy().copy()
        return withContext(Dispatchers.IO) { readPastedFiles(ProjectFiles(project, policy), paths) }
    }

    private fun confirmExternal(files: List<Path>): Boolean {
        val paths = JTextArea(files.joinToString("\n"), minOf(files.size, 5), 38).apply { isEditable = false }
        return JOptionPane.showConfirmDialog(this, arrayOf("以下项目外文件将作为本次请求的只读附件。发送后，当前模型会收到图片或文本片段。",
            JBScrollPane(paths)), "添加项目外文件？", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE) == JOptionPane.OK_OPTION
    }

    private fun addRef(a: Attachment) {
        if (task != null) return
        if (a.file.isDirectory || !a.file.isInLocalFileSystem || a.file.fileType.isBinary) return notice("请添加本地文本文件。")
        attachments.removeAll { it.file == a.file }
        if (attachments.size + uploads.size >= 12) return notice("一次最多添加 12 项上下文。")
        attachments += a
        refreshChips(); input.requestFocusInWindow()
    }
    private fun editorFile() = if (project.isDefault) null else
        FileEditorManager.getInstance(project).selectedTextEditor?.document?.let { FileDocumentManager.getInstance().getFile(it) }

    private fun updateCurrent() {
        focusCheck?.cancel()
        val file = if (ready && settings().configured && project.basePath != null) editorFile() else null
        if (file != focused) {
            focused = null
            refreshChips()
        }
        if (file == null) return
        focusCheck = scope.launch {
            val allowed = withContext(Dispatchers.IO) { ProjectFiles(project, project.policy()).canAttach(file) }
            if (editorFile() == file) {
                focused = file.takeIf { allowed }
                refreshChips()
            }
        }
    }

    private fun refreshChips() {
        chips.removeAll()
        val current = focused?.takeIf { it.isValid }
        val explicit = attachments.firstOrNull { it.file == current }
        fun chip(a: Attachment, automatic: Boolean) {
            chips.row(RoundedPanel(7) { if (automatic) tint else UIUtil.getPanelBackground() }.apply {
                border = JBUI.Borders.empty(0, 8, 0, 4)
                val label = if (a.lines == null) JLabel(" " + a.label, a.file.fileType.icon, SwingConstants.LEADING)
                else JButton(" " + a.label, a.file.fileType.icon).apply {
                    horizontalAlignment = SwingConstants.LEADING
                    isContentAreaFilled = false
                    border = JBUI.Borders.empty()
                    foreground = JBUI.CurrentTheme.Link.Foreground.ENABLED
                    addActionListener {
                        if (a.file.isValid) OpenFileDescriptor(project, a.file, a.lines.first - 1, 0).navigate(true)
                    }
                }
                label.putClientProperty("html.disable", true)
                label.toolTipText = a.file.path
                add(label)
                val end = JPanel(BorderLayout(4,0)).apply { isOpaque = false }
                if (a.file == current) end.add(JLabel("当前文件").apply {
                    foreground = JBColor(0x285CAC, 0xA9C9FF)
                    font = JBFont.small()
                    toolTipText = "随编辑器切换，发送时按需提供代码片段"
                })
                if (!automatic) end.add(iconButton("移除 " + a.label, AllIcons.Actions.Close) {
                    if (task == null) { attachments.remove(a); refreshChips() }
                }, BorderLayout.EAST)
                add(end, BorderLayout.EAST)
                preferredSize = JBUI.size(1, 26)
            }, 2)
        }
        if (current != null) chip(explicit ?: Attachment(current), explicit == null)
        attachments.filter { it.file != current }.forEach { chip(it, false) }
        for (file in uploads) {
            chips.row(RoundedPanel(7) { UIUtil.getPanelBackground() }.apply {
                border = JBUI.Borders.empty(0, 8, 0, 4)
                val label = if (file.preview == null) JLabel(file.name, AllIcons.FileTypes.Text, SwingConstants.LEADING)
                else JButton(file.name, file.preview).apply {
                    isContentAreaFilled = false
                    border = JBUI.Borders.empty()
                    horizontalAlignment = SwingConstants.LEADING
                    addActionListener {
                        scope.launch {
                            val preview = withContext(Dispatchers.Default) { file.previewImage() }
                            JOptionPane.showMessageDialog(this@ChatPanel, JLabel(preview), file.name, JOptionPane.PLAIN_MESSAGE)
                        }
                    }
                }
                label.putClientProperty("html.disable", true)
                label.toolTipText = file.path?.toString() ?: "预览图片"
                add(label)
                add(iconButton("移除 " + file.name, AllIcons.Actions.Close) {
                    if (task == null) { uploads.remove(file); refreshChips() }
                }, BorderLayout.EAST)
                preferredSize = JBUI.size(1, 26)
            }, 2)
        }
        chipScroll.preferredSize = JBUI.size(1, minOf(4, chips.componentCount) * 28)
        chipScroll.isVisible = chips.componentCount > 0
        chips.revalidate(); chips.repaint()
    }
    private fun jump(path: String, line: Int) {
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                ProjectSearch(ProjectFiles(project,project.policy())).resolve(path)
            } ?: return@launch notice("文件已移动或被排除。")
            OpenFileDescriptor(project,file,(line-1).coerceAtLeast(0),0).navigate(true)
        }
    }
    private fun heading(text: String) = JLabel(text).apply { font = font.deriveFont(Font.BOLD) }
    private fun detail(item: Exchange): String {
        val auto = item.metrics?.routeReason
        val switched = item.metrics?.traces?.withIndex()?.firstOrNull { it.value.upgrade != null }
        val route = if (switched == null) auto else
            "第 ${switched.index + 1} 轮切换至 ${switched.value.model} · ${switched.value.upgrade?.label}"
        if (item.rounds <= 1 && item.reads == 0 && !item.compressed) return route.orEmpty()
        val source = when {
            item.compressed && item.reads == 0 -> "上下文已压缩"
            item.compressed -> "上下文已压缩 · 已读取 ${item.reads} 个文件"
            item.reads > 0 -> "已读取 ${item.reads} 个文件"
            else -> "已检索项目"
        }
        return listOfNotNull(route, source, "${item.rounds} 轮请求").joinToString(" · ")
    }

    private fun answerActions(item: Exchange) {
        val actions = strip(iconButton("复制回答", AllIcons.Actions.Copy) { copyAnswer(item.answer) })
        if (!item.reviewRepair) actions.add(iconButton("重试", AllIcons.Actions.Refresh) { start(item) })
        if (item.metrics != null) actions.add(metricsButton(item))
        item.execution?.let { attempts ->
            actions.add(iconButton("查看执行记录", AllIcons.Nodes.Console) { showChecks(this, attempts) })
        }
        timeline.row(actions, 5)
    }

    private fun render() {
        timeline.removeAll()
        showTitle()
        if (session.items.isEmpty()) {
            val edit = session.editing
            timeline.row(heading(if (edit) "想改哪里？" else "想了解项目的哪一部分？").apply {
                font = font.deriveFont(font.size2D + 3f)
            }, 27)
            timeline.row(messagePane().apply {
                text = if (edit) "直接描述需求。我会查找相关实现和测试，等你审阅后再修改。"
                    else "需要时我会搜索项目，引用相关文件和行号。问答模式不会修改代码。"
                foreground = UIUtil.getContextHelpForeground()
            }, 9)
            val examples = if (edit) listOf("为这个模块补充单元测试","检查边界条件并修复问题")
                else listOf("梳理项目结构和主要入口","解释当前文件的调用关系")
            for (example in examples) timeline.row(JButton(example, AllIcons.General.ArrowUp).apply {
                isContentAreaFilled = false
                horizontalAlignment = SwingConstants.LEFT
                border = JBUI.Borders.empty(5, 0)
                foreground = JBUI.CurrentTheme.Link.Foreground.ENABLED
                addActionListener { input.text = example; input.requestFocusInWindow() }
            }, 6)
        } else session.items.forEach { item ->
            lastTurnStart = timeline.componentCount
            timeline.row(questionBubble(project, item.prompt, item.edit, item.files, ::jump, item.uploads),
                if (lastTurnStart == 0) 6 else 21)
            timeline.assistant(item.model, item.complete)
            val summary = detail(item)
            if (summary.isNotEmpty()) {
                timeline.row(TaskSteps(summary).apply { complete(summary, item.metrics) }, 5)
            }
            val reply = ReplyView(project, item.files, ::jump)
            reply.show(parseReply(item.answer))
            timeline.row(reply.panel)
            answerActions(item)
            item.checkpoint?.takeIf { flows[session.id]?.record !== item }?.let { state ->
                timeline.row(messagePane().apply {
                    foreground = UIUtil.getContextHelpForeground()
                    text = "历史记录 · $state\n继续处理需重新检查文件并授权。"
                }, 5)
            }
        }
        timeline.revalidate(); timeline.repaint()
    }
    private fun refreshReview() {
        filesPanel.removeAll()
        val tab = reviews[session.id]
        if (tab != null) {
            val p = tab.proposal
            fun decide(accept: Boolean, file: FileChange? = null) {
                try {
                    if (!p.decide(project, accept, file)) notice(p.error.ifBlank { "文件已变化或不可写，请重新生成。" })
                    else notice("已采纳 " + p.accepted + " · 已拒绝 " + p.rejected)
                } catch (ex: Exception) { notice(problem(ex)) }
            }
            val pending = p.files.filter { it.pending.isNotEmpty() }
            if (pending.isNotEmpty()) {
                val rows = Stack()
                val counts = pending.map { it.delta() }
                filesPanel.row(heading("待审 " + pending.size + " 个文件    +" + counts.sumOf { it.first } + "  −" + counts.sumOf { it.second }))
                for (f in pending) {
                    rows.row(JPanel(BorderLayout()).apply {
                        add(JButton(f.toString()).apply {
                            horizontalAlignment = SwingConstants.LEFT
                            isContentAreaFilled = false
                            border = JBUI.Borders.empty(3,1)
                            toolTipText = "查看差异 · " + f.label
                            addActionListener {
                                val editors = FileEditorManager.getInstance(project).openFile(tab,true)
                                editors.filterIsInstance<ReviewEditor>().firstOrNull()?.view?.select(f)
                            }
                        })
                        add(strip(iconButton("采纳文件",AllIcons.Actions.Checked) { decide(true,f) },
                            iconButton("拒绝文件",AllIcons.Actions.Close) { decide(false,f) }),BorderLayout.EAST)
                    })
                }
                filesPanel.row(JBScrollPane(rows).apply {
                    border = JBUI.Borders.empty()
                    preferredSize = JBUI.size(1,minOf(4, pending.size)*32 + 2)
                    horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
                },4)
                filesPanel.row(strip(JButton("全部拒绝").apply { addActionListener { decide(false) } },
                    JButton("全部采纳").apply { addActionListener { decide(true) } }),3)
            } else filesPanel.row(heading("已处理   采纳 " + p.accepted + " 段   拒绝 " + p.rejected + " 段"))
            flows[session.id]?.let { review ->
                filesPanel.row(JLabel(" " + review.status).apply {
                    foreground = when (review.state) {
                        CheckState.FAILED, CheckState.TIMEOUT -> JBColor.namedColor("Label.errorForeground", JBColor(0xB3261E, 0xFF8B82))
                        CheckState.PASSED -> JBColor.namedColor("Label.successForeground", JBColor(0x227141, 0x79CE94))
                        else -> UIUtil.getContextHelpForeground()
                    }
                    icon = when (review.state) {
                        CheckState.FAILED, CheckState.TIMEOUT -> AllIcons.General.Error
                        CheckState.PASSED -> AllIcons.Actions.Checked
                        CheckState.STALE, CheckState.NO_TESTS, CheckState.UNAVAILABLE -> AllIcons.General.Warning
                        else -> null
                    }
                    toolTipText = text
                    accessibleContext.accessibleName = "验证状态"
                }, 4)
                val controls = strip()
                if (p.count > 0 || p.accepted > 0) {
                    controls.add(JButton(if (p.count > 0) "验证副本" else "验证当前工程").apply {
                        addActionListener { verifyReview(review, false) }
                    })
                    controls.add(iconButton("自选命令", AllIcons.Nodes.Console) { verifyReview(review, true) })
                }
                if (review.flow.attempts.isNotEmpty()) {
                    controls.add(iconButton("查看验证记录", AllIcons.General.History) {
                        showChecks(this, review.flow.attempts)
                    })
                }
                if (review.repairable) controls.add(JButton("生成修复").apply {
                    addActionListener { start(repair = review) }
                })
                if (controls.componentCount > 0) filesPanel.row(controls, 4)
            }
        }
        filesPanel.isVisible = tab != null && !tab.proposal.verifying
        filesPanel.revalidate(); filesPanel.repaint()
    }

    private fun verifyReview(review: EditReview, custom: Boolean) {
        if (task != null || review.proposal !== proposal) return
        task = scope.launch(start = CoroutineStart.LAZY) {
            review.proposal.verifying = true
            filesPanel.isVisible = false
            busy(true)
            notice("正在准备验证…")
            try {
                val result = review.verify(custom)
                if (result != null) persist()
                notice(when (result?.state) {
                    null -> "已跳过验证。"
                    CheckState.FAILED -> "可在验证记录中查看错误。"
                    CheckState.PASSED -> "结果仅适用于本次验证的内容。"
                    else -> result.diagnostic.ifBlank { result.summary }
                })
            } catch (ex: CancellationException) {
                notice("验证已停止。")
                throw ex
            } catch (ex: Exception) {
                notice(problem(ex))
            } finally {
                review.proposal.verifying = false
                task = null
                busy(false)
                refreshReview()
            }
        }
        task?.start()
    }

    private fun start(retry: Exchange? = null, repair: EditReview? = null, queued: QueuedPrompt? = null) {
        if (!ready || task != null || !settings().canSendCode()) return
        if (pasteLock.isLocked) return notice("正在处理附件，请稍后发送。")
        if (retry?.reviewRepair == true) return notice("请在验证当前工程后重新生成修复。")
        if (repair != null && (!repair.repairable || repair.proposal !== proposal)) return notice("请重新验证当前工程。")
        val fence = repair?.let { RepairScope.afterReview(it.proposal) }
        val extra = if (queued == null && repair == null && (retry == null || retry.uploads > 0)) uploads.toList() else emptyList()
        if (retry != null && retry.uploads > 0 && extra.isEmpty()) return notice("原附件未保存，请重新粘贴后重试。")
        if (extra.any { it.png != null } && models.acceptsImages == false)
            return notice("当前模型不支持图片，请切换到视觉模型。")
        val (question, links) = when {
            queued != null -> queued.text to queued.links
            repair != null -> repair.followUp() to emptyList()
            retry != null -> retry.prompt to retry.references.orEmpty()
            else -> input.question()
        }
        if (question.isBlank()) return notice("请先输入问题或需求。")
        val edit = retry?.edit ?: session.editing
        val config = settings()
        val selected = config.forMode(edit)
        if (selected.backend == Backend.OPENROUTER && (models.id.isBlank() || models.id != selected.model))
            return notice("请先选择当前 OpenRouter 密钥可用的模型。")
        if ((proposal?.count ?: 0) > 0 && JOptionPane.showConfirmDialog(this,
            "新请求将丢弃本轮尚未处理的建议，已采纳内容保留。","CodeTwill",JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return
        val selections = links.map { it.attachment }
        val refs = fence?.acceptedSources(project) ?: (selections + attachments.filterNot { a ->
            a in selections || (a.range == null && selections.any { it.file == a.file })
        })
        if (refs.size + extra.size > 12) return notice("一次最多添加 12 项上下文。")
        val current = if (repair == null) editorFile() else null
        val index = session.items.indexOfFirst { it === retry }
        val replaceLast = index >= 0 && index == session.items.lastIndex
        val prior = if (index < 0) session.items.toList() else session.items.take(index)
        val choice = try {
            config.decide(RouteInput.from(edit, question, prior, refs, current, extra), models.available)
        } catch (ex: ServiceProblem) { return notice(problem(ex)) }
        val endpoint = choice.endpoint
        clearReview(); refreshReview()
        if (retry == null && repair == null && queued == null) input.text = ""
        val answer = ReplyView(project, emptyList(), ::jump)
        val streamed = MutableStateFlow<TaskResult?>(null)
        val progress = TaskSteps(choice.reason ?: "分析需求…")
        val first = session.items.isEmpty()
        if (first) timeline.removeAll()
        if (replaceLast) {
            while (timeline.componentCount > lastTurnStart) timeline.remove(timeline.componentCount - 1)
        }
        lastTurnStart = timeline.componentCount
        val paths = retry?.files ?: links.map { it.path }
        val questionRow = timeline.row(questionBubble(project, question, edit, paths, ::jump, extra.size),
            if (lastTurnStart == 0) 6 else 21)
        val author = timeline.assistant(endpoint.model)
        val statusRow = timeline.row(progress, 5)
        timeline.row(answer.panel)
        timeline.revalidate()
        transcript.followAnswer()
        val running = TaskControl(question) { owner, update ->
            SwingUtilities.invokeLater {
                if (control !== owner || task?.isActive != true || !scope.isActive) return@invokeLater
                liveCost.text = update.status
                liveCost.toolTipText = update.status
                taskControls()
                if (interrupted?.checkpoint != update.checkpoint) {
                    interrupted = interrupted?.copy(checkpoint = update.checkpoint)
                    persist()
                }
            }
        }
        control = running
        liveCost.text = "准备请求…"
        interrupted = Exchange(question, "上次请求未完成。", endpoint.base, endpoint.model, emptyList(), edit,
            false, uploads = extra.size, checkpoint = "任务中断，未自动续跑。", reviewRepair = repair != null)
        persist()
        amended = {
            streamed.value = null
            answer.show(emptyList(), emptyList())
            progress.update("已补充要求，等待下一轮")
            questionRow.removeAll()
            questionRow.add(questionBubble(project, running.prompt, edit, paths, ::jump, extra.size))
            timeline.revalidate()
            timeline.repaint()
            interrupted = interrupted?.copy(prompt = running.prompt)
            persist()
        }
        busy(true)
        task = scope.launch(start = CoroutineStart.LAZY) {
            val active = currentCoroutineContext().job
            var parseNs = 0L
            var renderNs = 0L
            suspend fun render(item: TaskResult, streaming: Boolean) {
                val request = running.prompt
                val (blocks, nanos) = withContext(Dispatchers.Default) {
                    val start = System.nanoTime()
                    parseReply(item.text, streaming) to (System.nanoTime() - start)
                }
                if (project.isDisposed || !scope.isActive || request != running.prompt ||
                    streaming && streamed.value == null) return
                parseNs += nanos
                val start = System.nanoTime()
                answer.show(blocks, item.files)
                renderNs += System.nanoTime() - start
            }
            val renderJob = launch {
                streamed.collect { partial ->
                    if (partial == null) return@collect
                    render(partial, true)
                    if (first && partial.title != null && partial.title != session.title) {
                        session.title = partial.title
                        showTitle()
                    }
                    progress.update("正在回答…")
                    delay(if (transcript.following) 60 else 180)
                }
            }
            val agent = AssistantTask(project, endpoint, edit, first, uploads = extra, route = choice)
            agent.control = running
            val flow = if (edit) EditWorkflow(project, prompts, project.policy().verification, fence) else null
            agent.workflow = flow
            var result: TaskResult? = null
            try {
                result = agent.run(question,prior,refs,current,
                    { text -> SwingUtilities.invokeLater { if (task === active && result == null) { progress.update(text); notice(text) } } },
                    { partial -> streamed.value = partial })
                notice(when {
                    !result.complete -> "未完成，请查看回答。"
                    result.proposal != null -> "请点击文件审阅差异"
                    !flow?.notice.isNullOrBlank() -> flow.notice
                    else -> "已完成"
                })
            } catch (ex: CancellationException) { notice("已停止。"); throw ex }
            catch (ex: Exception) { notice(problem(ex)); result = TaskResult(problem(ex), emptyList(),null,false) }
            finally {
                flow?.detach()
                renderJob.cancel()
                control = null
                amended = null
                interrupted = null
                val x = result?.takeIf { active.isActive } ?: streamed.value?.copy(complete = false, proposal = null)
                    ?: TaskResult("已停止。", emptyList(), null, false)
                if (first) session.title = x.title ?: session.title ?: localTitle(question, x.files.firstOrNull())
                val metrics = agent.metrics()
                val model = metrics.traces.lastOrNull()?.model ?: endpoint.model
                val record = Exchange(running.prompt, x.text, endpoint.base, model, x.files, edit, x.complete,
                    metrics.rounds, x.reads, metrics, x.compressed, extra.size, reviewRepair = repair != null)
                if (x.complete && extra.isNotEmpty()) {
                    uploads.clear()
                    refreshChips()
                }
                record.references = links
                if (replaceLast) session.items[index] = record else session.items += record
                if (flow != null && x.proposal != null && scope.isActive) {
                    val p = x.proposal
                    val id = session.id
                    val review = EditReview(flow, record, p)
                    reviews[id] = ReviewFile(p)
                    flows[id] = review
                    review.checkpoint()
                    p.listen {
                        if (flows[id] === review && p.active && scope.isActive) {
                            review.invalidate()
                            if (session.id == id) refreshReview()
                            persist()
                        }
                    }
                } else if (flow != null) {
                    record.execution = flow.attempts.toList().takeIf { it.isNotEmpty() }
                    record.checkpoint = when {
                        result == null -> "已停止，没有继续执行。"
                        flow.notice.isNotEmpty() -> flow.notice
                        else -> null
                    }
                }
                try {
                    withContext(NonCancellable) { render(x, false) }
                    if (!project.isDisposed && scope.isActive) {
                        showTitle()
                        author.text = " " + model + if (record.complete) "" else " · 未完成"
                        author.toolTipText = author.text
                        val summary = detail(record)
                        progress.complete(summary, metrics)
                        statusRow.isVisible = summary.isNotEmpty()
                        record.metrics = metrics.copy(parseMs = parseNs / 1_000_000, renderMs = renderNs / 1_000_000)
                        answerActions(record)
                        timeline.revalidate()
                        persist()
                        refreshReview()
                    }
                } finally {
                    task = null
                    busy(false)
                    if (!project.isDisposed && scope.isActive) advanceQueue(active.isActive && x.complete)
                }
            }
        }
        task?.start()
    }
    override fun dispose() {
        scope.cancel()
        setup.clear()
        reviews.values.forEach { it.proposal.invalidate() }
        reviews.clear()
        flows.clear()
        project.getServiceIfCreated(ProjectVerification::class.java)?.revoke()
    }
}
