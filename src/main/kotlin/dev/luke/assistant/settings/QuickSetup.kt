package dev.luke.assistant

import com.intellij.openapi.components.service
import com.intellij.util.ui.JBUI
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import kotlinx.coroutines.*
import java.awt.BorderLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import javax.swing.*

private fun noticeText(completion: Boolean) =
    "问答和编辑会发送问题、会话历史、相对路径和相关代码。长对话可能调用所选模型生成摘要。" +
        (if (completion) "行内补全会在输入时自动发送代码。智能预测下一处编辑优先在本地处理，每天最多额外请求 20 次。" else "") +
        "授权适用于所有项目，可在设置中撤回或按项目禁用。模型使用可能计费。"

internal fun dataNotice(completion: Boolean) = JBTextArea(noticeText(completion)).apply {
    isEditable = false
    isOpaque = false
    lineWrap = true
    wrapStyleWord = true
    font = UIManager.getFont("Label.font")
    columns = 18
    border = JBUI.Borders.empty(6, 0)
}

class QuickSetup(scope: CoroutineScope, status: (String) -> Unit) : JPanel(BorderLayout()) {
    private val field = JPasswordField(13)
    fun clear() { field.text = "" }
    init {
        val provider = JComboBox(ServiceOption.entries.toTypedArray())
        val base = JBTextField(13).also { ServiceOption.DEEPSEEK.configure(it) }
        val chat = ModelPicker(false)
        val fill = ModelPicker(true)
        val confirm = JButton("同意并启用 CodeTwill").apply { isEnabled = false }
        val result = JLabel("输入密钥会向所选地址请求模型列表。")
        var job: Job? = null
        fun profile(model: String) = Profile((provider.selectedItem as ServiceOption).backend, base.text.trim().trimEnd('/'), model)
        fun load(force: Boolean = false) {
            job?.cancel()
            confirm.isEnabled = false
            val p = profile("")
            val key = String(field.password).trim()
            chat.reset("")
            fill.reset("")
            if (p.backend != Backend.OLLAMA && key.isEmpty()) {
                result.text = "输入密钥会向所选地址请求模型列表。"
                return
            }
            job = scope.launch {
                if (!force) delay(550)
                result.text = "正在获取模型…"
                try {
                    val choices = Catalog.list(p.endpoint("chat"), key, force)
                    ensureActive()
                    chat.setChoices(choices, p.backend.defaultModel, accountOnly = p.backend == Backend.OPENROUTER)
                    val completions = fill.setChoices(choices, p.backend.defaultModel, accountOnly = p.backend == Backend.OPENROUTER)
                    result.text = when {
                        choices.isEmpty() && p.backend == Backend.OPENROUTER -> "OpenRouter 目录没有聊天模型"
                        choices.firstOrNull()?.publicCatalog == true -> "公共目录，权限未核实。请手动选模型。"
                        choices.isEmpty() -> "当前服务没有可用模型"
                        fill.id.isEmpty() -> "仅启用对话和编辑，可在设置中另配补全"
                        else -> "对话 ${choices.size} 个模型 · 补全 $completions 个"
                    }
                    if (chat.id.isEmpty()) return@launch
                    confirm.isEnabled = true
                } catch (ex: CancellationException) { throw ex }
                catch (ex: Exception) { result.text = problem(ex); result.toolTipText = result.text }
            }
        }
        border = JBUI.Borders.empty(8)
        val form = JPanel(GridBagLayout())
        val notice = dataNotice(true)
        fun row(control: JComponent, label: String? = null): JLabel? {
            val caption = label?.let { JLabel(it).apply { labelFor = control } }
            if (caption != null) form.add(caption, GridBagConstraints().apply {
                anchor = GridBagConstraints.LINE_START
                insets = JBUI.insets(4, 0, 4, 10)
            })
            form.add(control, GridBagConstraints().apply {
                gridwidth = GridBagConstraints.REMAINDER
                weightx = 1.0
                this.fill = GridBagConstraints.HORIZONTAL
                insets = JBUI.insets(4, 0)
            })
            return caption
        }
        row(provider, "服务")
        row(base, "地址")
        row(field, "API Key")
        row(result)
        row(chat, "对话")
        val fillCaption = row(fill, "补全")!!
        row(notice)
        row(confirm)
        add(form, BorderLayout.NORTH)
        field.accessibleContext.accessibleName = "API Key"
        field.document.onChange { load() }
        base.document.onChange { field.text = ""; load() }
        provider.addActionListener {
            val option = provider.selectedItem as ServiceOption
            val supportsFill = option != ServiceOption.BAILIAN
            chat.verify.isVisible = option == ServiceOption.OPENROUTER
            option.configure(base)
            field.text = ""
            base.toolTipText = when (option) {
                ServiceOption.BAILIAN -> "北京地域通用 API Key · " + option.backend.base
                ServiceOption.OPENROUTER -> option.backend.base
                else -> null
            }
            fill.isVisible = supportsFill
            fillCaption.isVisible = supportsFill
            notice.text = noticeText(supportsFill)
            form.revalidate()
            form.repaint()
        }
        chat.onPick = { confirm.isEnabled = true }
        for (picker in listOf(chat, fill)) picker.refresh.addActionListener { load(true) }
        chat.verify.addActionListener {
            chat.verifyModels(scope, profile("").endpoint("chat"), String(field.password).trim()) { load(true) }
        }
        field.addActionListener { if (confirm.isEnabled) confirm.requestFocusInWindow() else load(true) }
        confirm.addActionListener {
            if (settings().configured) return@addActionListener
            val completion = if (fill.id.isEmpty()) Profile() else profile(fill.id)
            val c = Config(profile(chat.id), completion, enabled = fill.id.isNotEmpty(), configured = true, dataConsent = true)
            val key = String(field.password).trim()
            confirm.isEnabled = false
            scope.launch {
                try {
                    Keys.write(c.target(true), key.ifEmpty { null })
                    service<Settings>().loadState(c)
                    clear()
                    status("已启用，可直接提问。")
                } catch (ex: CancellationException) { throw ex }
                catch (_: Exception) { status("凭证库保存失败，请重试。"); confirm.isEnabled = true }
            }
        }
    }
}
