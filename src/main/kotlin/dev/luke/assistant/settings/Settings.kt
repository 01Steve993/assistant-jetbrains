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
import com.intellij.util.ui.FormBuilder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.*

data class Profile(var backend: Backend = Backend.DEEPSEEK, var address: String = Backend.DEEPSEEK.base,
                   var model: String = Backend.DEEPSEEK.defaultModel) {
    fun endpoint(role: String) = Endpoint(backend, address.trim(), model.trim(), role)
}
data class Config(var chat: Profile = Profile(), var fill: Profile = Profile(), var share: Boolean = true,
                  var enabled: Boolean = true, var configured: Boolean = false,
                  var efforts: Map<String, Effort> = emptyMap(), var dataConsent: Boolean = false) {
    fun canSendCode() = configured && dataConsent

    private val Endpoint.preferenceKey get() = "$base|$model"

    fun target(chatting: Boolean): Endpoint {
        val e = chat.endpoint("chat")
        if (!chatting) return fill.endpoint(if (share && fill.endpoint("").base == e.base) "chat" else "fill")
        val saved = efforts[e.preferenceKey] ?: return e
        return if (saved in e.efforts) e.copy(effort = saved) else e
    }

    fun withEffort(effort: Effort): Config {
        val e = chat.endpoint("chat")
        require(effort in e.efforts)
        return copy(efforts = if (effort == e.effort) efforts - e.preferenceKey else efforts + (e.preferenceKey to effort))
    }
}

@Service(Service.Level.APP)
@State(name = "Assistant", storages = [Storage("Assistant.xml", roamingType = RoamingType.DISABLED)])
class Settings : PersistentStateComponent<Config> {
    private val config = MutableStateFlow(Config())
    internal val updates: StateFlow<Config> get() = config
    override fun getState() = config.value
    override fun loadState(state: Config) { config.value = state }
}

data class Policy(var enabled: Boolean = true, var smart: Boolean = true, var exclusions: String = "")
@Service(Service.Level.PROJECT)
@State(name = "AssistantProject", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ProjectSettings : PersistentStateComponent<Policy> {
    @Volatile private var policy = Policy()
    override fun getState() = policy
    override fun loadState(state: Policy) { policy = state }
}

fun settings() = service<Settings>().state
fun Project.policy() = service<ProjectSettings>().state
object Keys {
    private fun attr(e: Endpoint) = CredentialAttributes(e.keyId, "API key")
    suspend fun read(e: Endpoint) = withContext(Dispatchers.IO) { PasswordSafe.instance.getPassword(attr(e)).orEmpty() }
    suspend fun write(e: Endpoint, value: String?) = withContext(Dispatchers.IO) {
        PasswordSafe.instance.setPassword(attr(e), value)
    }
}

private class ServerForm(val chatting: Boolean) {
    val provider = JComboBox(Backend.entries.toTypedArray())
    val base = JBTextField(32)
    val model = ModelPicker(!chatting)
    val manual = JButton("高级…")
    val secret = JPasswordField()
    val clear = JCheckBox("删除已保存的密钥")
    val test = JButton(if (chatting) "测试聊天" else "测试补全")
    val result = JLabel(" ")
    val panel = FormBuilder.createFormBuilder()
        .addLabeledComponent("服务", provider).addLabeledComponent("API 基础地址", base)
        .addLabeledComponent("密钥（留空保留）", secret).addLabeledComponent("模型", model)
        .addComponent(clear).addComponent(JPanel(FlowLayout(FlowLayout.LEADING, 0, 2)).apply {
            add(test); add(manual); add(result)
        }).panel
    init {
        model.status = { result.text = "  " + it }
        manual.addActionListener {
            val id = JOptionPane.showInputDialog(panel, "手动指定模型 ID", model.id)?.trim()
            if (!id.isNullOrEmpty() && id.none { it.isISOControl() || it == '<' }) model.reset(id)
        }
        panel.border = BorderFactory.createTitledBorder(if (chatting) "侧栏聊天与编辑" else "行内补全 · 需要支持前后缀的接口")
        provider.addActionListener {
            val backend = provider.selectedItem as Backend
            base.text = backend.base
            base.isEditable = backend != Backend.DEEPSEEK
            model.reset(backend.defaultModel)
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
        provider.selectedItem = p.backend
        base.text = p.address; model.reset(p.model)
        secret.text = ""; clear.isSelected = false; result.text = " "
    }
    fun profile() = Profile(provider.selectedItem as Backend, base.text.trim().trimEnd('/'), model.id)
    fun change() = if (clear.isSelected) "" else String(secret.password).trim().ifEmpty { null }
}

class SettingsPage : Configurable {
    private val chat = ServerForm(true)
    private val fill = ServerForm(false)
    private val share = JCheckBox("地址相同时复用聊天密钥")
    private val consent = JCheckBox("允许向所选服务发送问题、近期对话、相对路径和相关代码")
    private val enable = JCheckBox("启用行内补全（输入停顿后自动请求）")
    private var scope: CoroutineScope? = null
    override fun getDisplayName() = "CodeTwill"

    override fun createComponent(): JComponent {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.EDT)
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
            form.test.addActionListener { test(form) }
        }
        return FormBuilder.createFormBuilder()
            .addComponent(JLabel("<html>输入密钥会获取模型列表。连接测试只发送合成样例。模型使用可能计费。<br>授权适用于所有项目，开启补全后会在输入时自动发送代码。可在「CodeTwill · 项目隐私」限制范围。</html>"))
            .addComponent(consent).addComponent(chat.panel).addComponent(enable).addComponent(share).addComponent(fill.panel)
            .addComponentFillVertically(JPanel(), 0).panel
    }

    private fun config() = settings().copy(chat = chat.profile(), fill = fill.profile(), share = share.isSelected,
        enabled = enable.isSelected, configured = true, dataConsent = consent.isSelected)
    private fun updateKeys() {
        val own = config().target(false).credentialId != "chat"
        fill.secret.isEnabled = own; fill.clear.isEnabled = own
    }
    private fun discover(form: ServerForm, refresh: Boolean = false) {
        val active = scope ?: return
        val e = config().target(form.chatting)
        val source = if (e.credentialId == "chat") chat else fill
        val override = source.change()
        val saved = settings().target(form.chatting)
        if (source.clear.isSelected || (!refresh && override == null && e.backend != Backend.OLLAMA &&
                    (!settings().configured || e.keyId != saved.keyId))) {
            form.model.reset(form.model.id)
            return
        }
        form.model.load(active, e, override, refresh, settings().configured && e.keyId == saved.keyId && override == null)
    }
    private fun test(form: ServerForm) {
        val e = config().target(form.chatting)
        val overrideKey = (if (e.credentialId == "chat") chat else fill).change()
        form.test.isEnabled = false
        form.result.text = "  正在测试…"
        scope?.launch {
            try {
                e.uri(form.chatting)
                val key = overrideKey ?: Keys.read(e)
                val reply = if (form.chatting) Client.stream(e, key, turns = listOf(Turn("user", "Reply with OK.")), timeoutMs = 20000)
                    else Client.stream(e, key, fill = Infill("def add(a, b):\n    return a + ", "\n\nassert add(1, 2) == 3", 16), timeoutMs = 20000)
                form.result.text = if (reply.finished) "  已收到有效响应" else "  已响应，未正常结束"
            } catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) { form.result.text = "  " + problem(ex) }
            finally { form.test.isEnabled = true }
        }
    }

    override fun isModified() = config().copy(configured = settings().configured) != settings() ||
        chat.change() != null || (fill.secret.isEnabled && fill.change() != null)
    override fun apply() {
        val c = config()
        try {
            c.target(true).uri(true)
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
        chat.reset(c.chat); fill.reset(c.fill); share.isSelected = c.share; enable.isSelected = c.enabled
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
    private val smart = JCheckBox("智能筛选工程声明与调用示例（关闭后只用当前文件补全）")
    private val rules = JBTextArea(8, 40)
    override fun getDisplayName() = "CodeTwill · 项目隐私"
    override fun createComponent(): JComponent = FormBuilder.createFormBuilder()
        .addComponent(enabled).addComponent(smart)
        .addComponent(JLabel("额外排除规则，每行一条。例如 private/** 或 *.config"))
        .addComponent(JScrollPane(rules))
        .addComponent(JLabel("同时检查 .noai、.aiignore 和 .gitignore。添加排除规则不会删除历史。"))
        .addComponentFillVertically(JPanel(), 0).panel
    private fun current() = Policy(enabled.isSelected, smart.isSelected, rules.text)
    override fun isModified() = current() != project.policy()
    override fun apply() = project.service<ProjectSettings>().loadState(current())
    override fun reset() {
        val p = project.policy()
        enabled.isSelected = p.enabled; smart.isSelected = p.smart; rules.text = p.exclusions
    }
}
