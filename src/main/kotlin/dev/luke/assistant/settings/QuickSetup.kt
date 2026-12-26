package dev.luke.assistant

import com.intellij.openapi.components.service
import com.intellij.util.ui.JBUI
import com.intellij.ui.components.JBTextArea
import kotlinx.coroutines.*
import java.awt.BorderLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import javax.swing.*

internal fun dataNotice(completion: Boolean) = JBTextArea(
    "问答和编辑会向所选服务发送问题、近期对话、相对路径和相关代码。" +
        (if (completion) "行内补全会在输入时自动发送代码。" else "") +
        "授权适用于所有项目，可在设置中撤回或按项目禁用。模型使用可能计费。"
).apply {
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
        val provider = JComboBox(Backend.entries.toTypedArray())
        val base = JTextField(13).apply { isEditable = false; text = Backend.DEEPSEEK.base; caretPosition = 0 }
        val chat = ModelPicker(false)
        val fill = ModelPicker(true)
        val confirm = JButton("同意并启用 CodeTwill").apply { isEnabled = false }
        val result = JLabel("输入密钥会向所选地址请求模型列表。")
        var job: Job? = null
        fun profile(model: String) = Profile(provider.selectedItem as Backend, base.text.trim().trimEnd('/'), model)
        fun load(force: Boolean = false) {
            job?.cancel()
            confirm.isEnabled = false
            val p = profile("")
            val key = String(field.password).trim()
            if (p.backend != Backend.OLLAMA && key.isEmpty()) {
                result.text = "输入密钥会向所选地址请求模型列表。"
                chat.reset(""); fill.reset("")
                return
            }
            job = scope.launch {
                if (!force) delay(550)
                result.text = "正在获取模型…"
                try {
                    val choices = Catalog.list(p.endpoint("chat"), key, force)
                    ensureActive()
                    chat.setChoices(choices, p.backend.defaultModel)
                    fill.setChoices(choices, p.backend.defaultModel)
                    result.text = when {
                        choices.isEmpty() -> "当前服务没有可用模型"
                        fill.id.isEmpty() -> "仅启用对话和编辑，可在设置中另配补全"
                        else -> "已获取 " + choices.size + " 个模型"
                    }
                    if (chat.id.isEmpty()) return@launch
                    confirm.isEnabled = true
                } catch (ex: CancellationException) { throw ex }
                catch (ex: Exception) { result.text = problem(ex); result.toolTipText = result.text }
            }
        }
        border = JBUI.Borders.empty(8)
        val form = JPanel(GridBagLayout())
        fun row(control: JComponent, label: String? = null) {
            if (label != null) form.add(JLabel(label).apply { labelFor = control }, GridBagConstraints().apply {
                anchor = GridBagConstraints.LINE_START
                insets = JBUI.insets(4, 0, 4, 10)
            })
            form.add(control, GridBagConstraints().apply {
                gridwidth = GridBagConstraints.REMAINDER
                weightx = 1.0
                this.fill = GridBagConstraints.HORIZONTAL
                insets = JBUI.insets(4, 0)
            })
        }
        row(provider, "服务")
        row(base, "地址")
        row(field, "API Key")
        row(result)
        row(chat, "对话")
        row(fill, "补全")
        row(dataNotice(true))
        row(confirm)
        add(form, BorderLayout.NORTH)
        field.accessibleContext.accessibleName = "API Key"
        field.document.onChange { load() }
        base.document.onChange { field.text = ""; load() }
        provider.addActionListener {
            val p = provider.selectedItem as Backend
            base.isEditable = p != Backend.DEEPSEEK
            base.text = p.base
        }
        for (picker in listOf(chat, fill)) picker.refresh.addActionListener { load(true) }
        field.addActionListener { if (confirm.isEnabled) confirm.requestFocusInWindow() else load(true) }
        confirm.addActionListener {
            if (settings().configured) return@addActionListener
            val c = Config(profile(chat.id), profile(fill.id), enabled = fill.id.isNotEmpty(), configured = true, dataConsent = true)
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
