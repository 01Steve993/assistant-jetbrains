package dev.luke.assistant

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.components.*
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.Project
import com.intellij.openapi.application.EDT
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.components.fields.IntegerField
import com.intellij.util.ui.FormBuilder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.*

data class Profile(var backend: Backend = Backend.DEEPSEEK, var address: String = Backend.DEEPSEEK.base,
                   var model: String = Backend.DEEPSEEK.defaultModel) {
    fun endpoint(role: String) = Endpoint(backend, address.trim(), model.trim(), role)
}
fun Endpoint.chatEfforts(info: ModelInfo?): List<Effort> {
    if (info == null || info.id != model || info.effortLevels.isEmpty()) return efforts
    return when (backend) {
        Backend.OPENROUTER -> if (info.parameters?.none { it == "reasoning" || it == "reasoning_effort" } == true)
            listOf(Effort.DEFAULT) else listOf(Effort.DEFAULT) + info.effortLevels
        Backend.DEEPSEEK -> info.effortLevels
        Backend.COMPATIBLE -> if (info.parameters?.contains("reasoning_effort") == true)
            listOf(Effort.DEFAULT) + info.effortLevels.filter { !officialOpenAI || it in efforts }
            else efforts
        else -> efforts
    }
}

fun Endpoint.fillEfforts(info: ModelInfo?): List<Effort> = if (backend == Backend.OPENROUTER)
    chatEfforts(info).filterNot { it == Effort.DEFAULT }.sorted() else fillEfforts

private fun Endpoint.canRestore(level: Effort) = level in efforts || backend == Backend.OPENROUTER ||
    backend == Backend.DEEPSEEK || backend == Backend.COMPATIBLE && !officialOpenAI

data class Config(var chat: Profile = Profile(), var fill: Profile = Profile(), var share: Boolean = true,
                  var enabled: Boolean = true, var configured: Boolean = false,
                  var efforts: Map<String, Effort> = emptyMap(), var dataConsent: Boolean = false,
                  var editModels: Map<String, String> = emptyMap(), var prices: Map<String, PriceFields> = emptyMap(),
                  var fillTokenLimit: Int = Context.DEFAULT_FILL_LIMIT, var adaptiveFill: Boolean = true,
                  var pasteWithStyle: Boolean = true, var pasteAsReference: Boolean = true,
                  var contextWindows: Map<String, Int> = emptyMap(), var nextEdits: Boolean = true) {
    fun canSendCode() = configured && dataConsent

    private val Endpoint.preferenceKey get() = "$base|$model"

    fun target(chatting: Boolean): Endpoint {
        val e = chat.endpoint("chat")
        if (!chatting) {
            val endpoint = fill.endpoint(if (share && fill.endpoint("").base == e.base) "chat" else "fill")
            val levels = endpoint.fillEfforts
            // Account-specific effort support is rechecked against the current catalog before sending.
            val level = efforts["inline|${endpoint.preferenceKey}"]?.takeIf {
                endpoint.backend == Backend.OPENROUTER || it in levels
            } ?: levels.firstOrNull()
            return if (level == null) endpoint else endpoint.copy(effort = level)
        }
        val saved = efforts[e.preferenceKey] ?: return e
        return if (e.canRestore(saved)) e.copy(effort = saved) else e
    }

    fun forMode(editing: Boolean): Endpoint {
        val normal = target(true)
        val id = if (editing) editModels[normal.base] else null
        if (id == null) return normal
        val e = chat.copy(model = id).endpoint("chat")
        val level = efforts["edit|${e.preferenceKey}"] ?: efforts[e.preferenceKey]
        return if (level != null && e.canRestore(level)) e.copy(effort = level) else e
    }

    fun withModel(model: String, editing: Boolean) = if (editing)
        copy(editModels = editModels + (target(true).base to model)) else copy(chat = chat.copy(model = model))

    fun withFillEffort(level: Effort, info: ModelInfo? = null): Config {
        val e = target(false)
        val levels = e.fillEfforts(info)
        require(level in levels || e.backend == Backend.OPENROUTER && level == Effort.DEFAULT)
        val key = "inline|${e.preferenceKey}"
        return copy(efforts = if (level == Effort.DEFAULT || level == levels.firstOrNull()) efforts - key else efforts + (key to level))
    }

    fun window(e: Endpoint) = contextWindows[e.preferenceKey] ?: Context.DEFAULT_WINDOW

    fun withWindow(e: Endpoint, size: Int): Config {
        require(size in Context.windowLimits)
        return copy(contextWindows = if (size == Context.DEFAULT_WINDOW) contextWindows - e.preferenceKey
            else contextWindows + (e.preferenceKey to size))
    }

    fun withEffort(effort: Effort, editing: Boolean = false, info: ModelInfo? = null): Config {
        val e = forMode(editing)
        require(effort in e.chatEfforts(info))
        if (editing) return withModel(e.model, true).copy(efforts = efforts + ("edit|${e.preferenceKey}" to effort))
        return copy(efforts = if (effort == chat.endpoint("chat").effort) efforts - e.preferenceKey else efforts + (e.preferenceKey to effort))
    }

    fun priceFor(e: Endpoint) = prices[e.preferenceKey]

    fun withPrice(e: Endpoint, fields: PriceFields?) = copy(prices =
        if (fields == null) prices - e.preferenceKey else prices + (e.preferenceKey to fields))
}

@Service(Service.Level.APP)
@State(name = "Assistant", storages = [Storage("Assistant.xml", roamingType = RoamingType.DISABLED)])
class Settings : PersistentStateComponent<Config> {
    private val config = MutableStateFlow(Config())
    private var backup: UpgradePreferences? = null
    override fun initializeComponent() {
        val saved = service<UpgradePreferences>()
        config.value = saved.restore(config.value)
        saved.remember(config.value)
        backup = saved
    }
    internal val updates: StateFlow<Config> get() = config
    override fun getState() = config.value
    override fun loadState(state: Config) {
        val old = config.value
        config.value = state
        backup?.remember(state)
        if (old.canSendCode() && (!state.canSendCode() || old.target(true).keyId != state.target(true).keyId))
            revokeExternalPermissions()
        if (old.enabled != state.enabled || old.canSendCode() != state.canSendCode() ||
            old.fillTokenLimit != state.fillTokenLimit || old.adaptiveFill != state.adaptiveFill ||
            old.nextEdits != state.nextEdits || old.target(false) != state.target(false)) invalidateInlineSessions()
    }
}

data class Policy(var enabled: Boolean = true, var smart: Boolean = true, var exclusions: String = "",
                  var verification: VerifyMode = VerifyMode.SMART)
@Service(Service.Level.PROJECT)
@State(name = "AssistantProject", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ProjectSettings(private val project: Project) : PersistentStateComponent<Policy> {
    @Volatile private var policy = Policy()
    override fun getState() = policy
    override fun loadState(state: Policy) {
        val old = policy
        policy = state
        if (state != old) project.getServiceIfCreated(InlineState::class.java)?.invalidateVisible()
        if (state != old) project.getServiceIfCreated(NextEdits::class.java)?.invalidate()
        if (state != old) project.getServiceIfCreated(ExternalTools::class.java)?.revoke()
    }
}

fun settings() = service<Settings>().state
fun Project.policy() = service<ProjectSettings>().state
object Keys {
    private val changes = java.util.concurrent.atomic.AtomicLong()
    internal val revision get() = changes.get()
    internal val openRouterChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private fun attr(e: Endpoint) = CredentialAttributes(e.keyId, "API key")
    suspend fun read(e: Endpoint) = withContext(Dispatchers.IO) { PasswordSafe.instance.getPassword(attr(e)).orEmpty() }
    suspend fun write(e: Endpoint, value: String?) = withContext(Dispatchers.IO) {
        PasswordSafe.instance.setPassword(attr(e), value)
        changes.incrementAndGet()
        if (e.keyId == settings().target(true).keyId) revokeExternalPermissions()
        if (e.keyId == settings().target(false).keyId) invalidateInlineSessions()
        if (e.backend == Backend.OPENROUTER) openRouterChanges.emit(Unit)
    }
}

internal enum class ServiceOption(val backend: Backend) {
    DEEPSEEK(Backend.DEEPSEEK), OPENAI(Backend.COMPATIBLE),
    BAILIAN(Backend.BAILIAN), OPENROUTER(Backend.OPENROUTER), OLLAMA(Backend.OLLAMA), CUSTOM(Backend.COMPATIBLE);

    override fun toString() = if (this == CUSTOM) "自定义" else backend.label

    fun configure(address: JBTextField) {
        address.isEditable = this == CUSTOM || this == OLLAMA || this == BAILIAN
        address.emptyText.text = if (this == CUSTOM) "填写 OpenAI 格式的 API 地址" else ""
        address.text = if (this == CUSTOM) "" else backend.base
        address.caretPosition = 0
    }
}

private class ServerForm(val chatting: Boolean, options: FormBuilder.() -> Unit = {}) {
    val provider = JComboBox(ServiceOption.entries.filter { chatting || it != ServiceOption.BAILIAN }.toTypedArray())
    val base = JBTextField()
    val model = ModelPicker(!chatting)
    val manual = JButton("高级…")
    val secret = JPasswordField(13)
    val clear = JCheckBox("删除已保存的密钥")
    val test = JButton(if (chatting) "测试聊天" else "测试补全")
    val result = JLabel(" ")
    val panel = FormBuilder.createFormBuilder()
        .addLabeledComponent(JLabel("服务").apply { labelFor = provider }, JPanel(BorderLayout()).apply { add(provider) })
        .addLabeledComponent("API 基础地址", base)
        .addLabeledComponent(JLabel("密钥（留空保留）").apply { labelFor = secret }, JPanel(BorderLayout()).apply { add(secret) })
        .addLabeledComponent("模型", model)
        .apply(options)
        .addComponent(clear).addComponent(JPanel(FlowLayout(FlowLayout.LEADING, 0, 2)).apply {
            add(test); add(manual); add(result)
        }).panel
    init {
        model.status = { result.text = "  " + it }
        manual.addActionListener {
            val id = JOptionPane.showInputDialog(panel, "手动指定模型 ID", model.id)?.trim()
            if (!id.isNullOrEmpty() && id.none { it.isISOControl() || it == '<' }) model.reset(id)
        }
        panel.border = BorderFactory.createTitledBorder(if (chatting) "侧栏聊天与编辑" else "行内补全")
        provider.addActionListener {
            val service = provider.selectedItem as ServiceOption
            manual.isEnabled = service != ServiceOption.OPENROUTER
            model.verify.isVisible = chatting && service == ServiceOption.OPENROUTER
            service.configure(base)
            model.reset(service.backend.defaultModel)
            secret.text = ""; clear.isSelected = false
            result.text = " "
        }
        base.document.addDocumentListener(object : com.intellij.ui.DocumentAdapter() {
            override fun textChanged(event: javax.swing.event.DocumentEvent) {
                secret.text = ""; clear.isSelected = false; result.text = " "
            }
        })
    }
    fun reset(p: Profile) {
        provider.selectedItem = when (p.backend) {
            Backend.DEEPSEEK -> ServiceOption.DEEPSEEK
            Backend.BAILIAN -> ServiceOption.BAILIAN
            Backend.OPENROUTER -> ServiceOption.OPENROUTER
            Backend.OLLAMA -> ServiceOption.OLLAMA
            Backend.COMPATIBLE -> if (p.endpoint("").officialOpenAI) ServiceOption.OPENAI else ServiceOption.CUSTOM
        }
        base.text = p.address
        model.reset(if (p.backend == Backend.OPENROUTER) "" else p.model)
        secret.text = ""; clear.isSelected = false; result.text = " "
    }
    fun profile() = Profile((provider.selectedItem as ServiceOption).backend, base.text.trim().trimEnd('/'), model.id)
    fun change() = if (clear.isSelected) "" else String(secret.password).trim().ifEmpty { null }
}

class SettingsPage : Configurable {
    private val styledPaste = JCheckBox("粘贴时保留文本样式").apply {
        toolTipText = "保留表格、粗体、斜体、下划线等，字号跟随输入框。表格以 Markdown 发送。"
    }
    private val referencePaste = JCheckBox("将复制的项目代码粘贴为行号链接").apply {
        toolTipText = "识别编辑器复制的代码和原始行号。右键可临时粘贴原文。"
    }
    private val window = IntegerField("上下文长度", Context.windowLimits.first, Context.windowLimits.last).apply {
        columns = 8
        isCanBeEmpty = false
        accessibleContext.accessibleName = "上下文长度"
        toolTipText = "当前模型的总 Token 预算，含回复预留。自动压缩可能调用一次模型并产生费用，保留本地原文。"
    }
    private val chat = ServerForm(true) {
        addLabeledComponent(JLabel("上下文长度").apply { labelFor = window }, JPanel(FlowLayout(FlowLayout.LEADING, 0, 0)).apply {
            add(window)
            add(JLabel("  Token · 自动压缩"))
        })
        addComponent(referencePaste)
        addComponent(styledPaste)
    }
    private val limit = IntegerField("行内补全 Token 上限", Context.fillLimits.first, Context.fillLimits.last).apply {
        columns = 6
        isCanBeEmpty = false
        accessibleContext.accessibleName = "行内补全 Token 上限"
        toolTipText = "每次行内补全最多生成 1–4096 个 Token，仅影响行内补全。"
    }
    private val adaptive = JCheckBox("按上下文自动调低").apply {
        toolTipText = "根据代码选择 64、128、256 或 512，最多使用左侧上限。取消勾选后使用固定上限。"
    }
    private val strength = EffortPicker {}.apply {
        accessibleContext.accessibleName = "行内补全思考强度"
        toolTipText = "仅影响行内补全。默认使用该模型最低档位，较高档位可能增加延迟和用量。"
    }
    private val strengthLabel = JLabel("思考强度").apply { labelFor = strength }
    private val fill = ServerForm(false) {
        addLabeledComponent("快捷键", JLabel(inlineShortcuts()))
        addLabeledComponent(strengthLabel, strength)
        addLabeledComponent(JLabel("Token 上限").apply { labelFor = limit }, JPanel(FlowLayout(FlowLayout.LEADING, 0, 0)).apply {
            add(limit)
            add(Box.createHorizontalStrut(com.intellij.util.ui.JBUI.scale(8)))
            add(adaptive)
        })
    }
    private val share = JCheckBox("地址相同时复用聊天密钥")
    private val consent = JCheckBox("允许向所选服务发送问题、会话历史、相对路径和相关代码")
    private val enable = JCheckBox("启用行内补全（输入停顿后自动请求）")
    private val nextEdits = JCheckBox("智能预测下一处编辑（本地优先，每天最多 20 次额外请求）")
    private var scope: CoroutineScope? = null
    private var loadedChat: Profile? = null
    private var loadedFill: Profile? = null
    override fun getDisplayName() = "CodeTwill"

    override fun createComponent(): JComponent {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
        chat.model.onSelectionChanged = {
            val profile = chat.profile()
            if (profile.model.isNotEmpty() && profile != loadedChat) {
                loadedChat = profile
                window.value = settings().window(profile.endpoint("chat"))
            }
        }
        fill.model.onSelectionChanged = {
            val profile = fill.profile()
            val e = settings().copy(fill = profile).target(false)
            val levels = e.fillEfforts(fill.model.selected)
            val previous = (strength.selectedItem as? Effort)?.takeIf { profile == loadedFill }
            val saved = previous ?: e.effort
            val stale = e.backend == Backend.OPENROUTER && saved != Effort.DEFAULT && saved !in levels
            val choices = if (stale && levels.isEmpty()) listOf(Effort.DEFAULT) else levels
            strength.setLevels(choices, if (saved == Effort.DEFAULT) choices.firstOrNull() ?: saved else saved)
            strength.isVisible = choices.isNotEmpty()
            strengthLabel.isVisible = strength.isVisible
            loadedFill = profile
            fill.panel.revalidate()
        }
        share.addActionListener { updateKeys(); discover(fill) }
        for (form in listOf(chat, fill)) {
            form.base.document.onChange {
                consent.isSelected = false
                form.model.reset("")
                updateKeys()
                SwingUtilities.invokeLater { discover(form); if (form === chat) discover(fill) }
            }
            val changed = {
                discover(form)
                if (form === chat && !fill.secret.isEnabled) discover(fill)
            }
            form.secret.document.onChange(changed)
            form.clear.addActionListener { changed() }
            form.model.refresh.addActionListener { discover(form, true) }
            if (form.chatting) form.model.verify.addActionListener {
                scope?.let { form.model.verifyModels(it, config().target(true), form.change()) { discover(form, true) } }
            }
            form.test.addActionListener { test(form) }
        }
        return FormBuilder.createFormBuilder()
            .addComponent(JLabel("<html>输入密钥会获取模型列表。连接测试只发送合成样例。模型使用可能计费。<br>授权适用于所有项目，可在「CodeTwill · 项目隐私」限制范围。<br>开启补全后，输入时会自动发送相关代码。</html>"))
            .addComponent(consent).addComponent(chat.panel).addComponent(enable).addComponent(nextEdits)
            .addComponent(share).addComponent(fill.panel)
            .addComponentFillVertically(JPanel(), 0).panel
    }

    private fun config(): Config {
        val saved = settings()
        val profile = chat.profile()
        // Loading or clearing a key must not erase the saved preference or expose it as a choice.
        if (profile.backend == Backend.OPENROUTER && saved.chat.backend == profile.backend &&
            profile.model.isBlank() && chat.change().isNullOrEmpty()) profile.model = saved.chat.model
        val inline = fill.profile()
        val source = if (share.isSelected && inline.address == profile.address) chat else fill
        if (inline.backend == Backend.OPENROUTER && saved.fill.backend == inline.backend &&
            inline.model.isBlank() && source.change().isNullOrEmpty()) inline.model = saved.fill.model
        val c = saved.copy(chat = profile, fill = inline, share = share.isSelected,
            enabled = enable.isSelected, nextEdits = nextEdits.isSelected, configured = true, dataConsent = consent.isSelected,
            pasteWithStyle = styledPaste.isSelected, pasteAsReference = referencePaste.isSelected)
        val level = strength.selectedItem as? Effort
        return if (level != null && fill.model.id.isNotBlank()) c.withFillEffort(level, fill.model.selected) else c
    }
    private fun updateKeys() {
        val own = config().target(false).credentialId != "chat"
        fill.secret.isEnabled = own; fill.clear.isEnabled = own
    }
    private fun discover(form: ServerForm, refresh: Boolean = false) {
        val active = scope ?: return
        val e = config().target(form.chatting)
        val source = if (e.credentialId == "chat") chat else fill
        val override = source.change()
        val saved = settings()
        if (source.clear.isSelected || (!refresh && override == null && e.backend != Backend.OLLAMA &&
                    (!saved.configured || e.keyId != saved.target(source.chatting).keyId))) {
            form.model.reset(if (e.backend == Backend.OPENROUTER) "" else form.model.id)
            return
        }
        val preserve = saved.configured && e.keyId == saved.target(form.chatting).keyId && override == null
        form.model.load(active, e, override, refresh, preserve)
    }
    private fun test(form: ServerForm) {
        val c = config()
        val e = if (form.chatting) try {
            c.route(false, "Reply with OK.", 0, false, form.model.available)
        } catch (ex: ServiceProblem) {
            form.result.text = problem(ex)
            return
        } else c.target(false)
        if (e.backend == Backend.OPENROUTER && form.model.id.isBlank()) {
            form.result.text = "  请先选择当前密钥可用的模型。"
            return
        }
        val overrideKey = (if (e.credentialId == "chat") chat else fill).change()
        form.test.isEnabled = false
        form.result.text = "  正在测试…"
        scope?.launch {
            try {
                e.uri(form.chatting)
                val key = overrideKey ?: Keys.read(e)
                if (e.backend == Backend.OPENROUTER) Catalog.requireModel(e, key)
                val timeout = if (e.usesResponses) 90000L else 20000L
                val reply = if (form.chatting) Client.stream(e, key, turns = listOf(Turn("user", "Reply with OK.")),
                    timeoutMs = timeout, outputLimit = if (e.usesResponses) 256 else e.outputLimit)
                else Client.stream(e, key, fill = Infill("def add(a, b):\n    return a + ", "\n\nassert add(1, 2) == 3",
                    if (e.usesResponses) 256 else 16), timeoutMs = timeout)
                form.result.text = if (reply.finished) "  已收到有效响应" else "  已响应，未正常结束"
            } catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) {
                if (e.backend == Backend.OPENROUTER && ex is ServiceProblem && ex.status in listOf(401, 403, 404))
                    discover(form, true)
                form.result.text = "  " + problem(ex)
            }
            finally { form.test.isEnabled = true }
        }
    }

    override fun isModified() = config().copy(configured = settings().configured) != settings() ||
        window.text != settings().window(config().target(true)).toString() ||
        limit.text != settings().fillTokenLimit.toString() || adaptive.isSelected != settings().adaptiveFill ||
        chat.change() != null || (fill.secret.isEnabled && fill.change() != null)
    override fun apply() {
        limit.validateContent()
        window.validateContent()
        val c = config().copy(fillTokenLimit = limit.value, adaptiveFill = adaptive.isSelected)
            .let { it.withWindow(it.target(true), window.value) }
        try {
            if (c.chat.model == AUTO_MODEL) c.target(true).modelsUri() else c.target(true).uri(true)
            if (c.enabled && strength.isVisible && strength.selectedItem == null)
                throw ServiceProblem("当前补全模型不再支持原思考档位，请重新选择。")
            if (c.enabled) c.target(false).uri(false)
            else c.target(false).copy(model = "disabled").uri(false)
            val writes = listOf(chat, fill).filter { it.secret.isEnabled }.mapNotNull { form ->
                form.change()?.let { c.target(form.chatting) to it.ifEmpty { null } }
            }
            if (writes.isNotEmpty()) runWithModalProgressBlocking(com.intellij.platform.ide.progress.ModalTaskOwner.component(chat.panel), "保存模型密钥") {
                for ((e, value) in writes) Keys.write(e, value)
            }
            service<Settings>().loadState(c)
            reset()
        } catch (ex: CancellationException) { throw ex }
        catch (ex: Exception) { throw ConfigurationException(problem(ex)) }
    }
    override fun reset() {
        val c = settings()
        loadedChat = c.chat
        loadedFill = null
        window.value = c.window(c.target(true))
        chat.reset(c.chat); fill.reset(c.fill); share.isSelected = c.share; enable.isSelected = c.enabled
        nextEdits.isSelected = c.nextEdits
        limit.value = c.fillTokenLimit
        adaptive.isSelected = c.adaptiveFill
        styledPaste.isSelected = c.pasteWithStyle
        referencePaste.isSelected = c.pasteAsReference
        consent.isSelected = c.dataConsent
        updateKeys()
        discover(chat); discover(fill)
    }
    override fun disposeUIResources() { scope?.cancel(); scope = null; chat.secret.text = ""; fill.secret.text = "" }
}

fun problem(ex: Exception) = when (ex) {
    is ServiceProblem -> ex.message ?: "服务不可用。"
    is IllegalArgumentException -> "请检查模型名称和地址。远程地址必须使用 HTTPS。"
    else -> "请求失败，请检查文件权限、模型配置与凭证库。"
}

class ProjectPage(private val project: Project) : Configurable {
    private val enabled = JCheckBox("允许本项目请求模型服务（包括本地模型）")
    private val smart = JCheckBox("智能筛选工程声明、调用和同包风格示例（补全与编辑）")
    private val verification = JComboBox(VerifyMode.entries.toTypedArray())
    private val rules = JBTextArea(8, 40)
    override fun getDisplayName() = "CodeTwill · 项目隐私"
    override fun createComponent(): JComponent = FormBuilder.createFormBuilder()
        .addComponent(enabled).addComponent(smart)
        .addLabeledComponent("编辑验证顺序", verification)
        .addComponent(JLabel("智能选择会优先验证复杂或敏感改动。执行命令前需单独授权。"))
        .addComponent(JLabel("额外排除规则，每行一条。例如 private/** 或 *.config"))
        .addComponent(JScrollPane(rules))
        .addComponent(JLabel("同时检查 .noai、.aiignore 和 .gitignore。添加排除规则不会删除历史。"))
        .addComponentFillVertically(JPanel(), 0).panel
    private fun current() = Policy(enabled.isSelected, smart.isSelected, rules.text, verification.selectedItem as VerifyMode)
    override fun isModified() = current() != project.policy()
    override fun apply() = project.service<ProjectSettings>().loadState(current())
    override fun reset() {
        val p = project.policy()
        verification.selectedItem = p.verification
        enabled.isSelected = p.enabled; smart.isSelected = p.smart; rules.text = p.exclusions
    }
}
