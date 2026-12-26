package dev.luke.assistant

import com.intellij.openapi.components.service
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.*
import java.awt.BorderLayout
import javax.swing.*

class QuickSetup(scope: CoroutineScope, status: (String) -> Unit) : JPanel(BorderLayout()) {
    private val field = JPasswordField(16)
    fun clear() { field.text = "" }
    init {
        val provider = JComboBox(Backend.entries.toTypedArray())
        val base = JTextField(16).apply { isEditable = false; text = Backend.DEEPSEEK.base }
        val chat = ModelPicker(false)
        val fill = ModelPicker(true)
        val confirm = JButton("开始使用").apply { isEnabled = false }
        val result = JLabel("输入密钥后自动获取模型")
        var job: Job? = null
        fun profile(model: String) = Profile(provider.selectedItem as Backend, base.text.trim().trimEnd('/'), model)
        fun load(force: Boolean = false) {
            job?.cancel()
            confirm.isEnabled = false
            val p = profile("")
            val key = String(field.password).trim()
            if (p.backend != Backend.OLLAMA && key.isEmpty()) {
                result.text = "输入密钥后自动获取模型"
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
                    confirm.requestFocusInWindow()
                } catch (ex: CancellationException) { throw ex }
                catch (ex: Exception) { result.text = problem(ex); result.toolTipText = result.text }
            }
        }
        border = JBUI.Borders.empty(8)
        add(FormBuilder.createFormBuilder().addComponent(JLabel("连接模型服务"))
            .addLabeledComponent("服务", provider).addLabeledComponent("地址", base)
            .addLabeledComponent("API Key", field).addComponent(result)
            .addLabeledComponent("对话", chat).addLabeledComponent("补全", fill)
            .addComponent(JLabel("启用后允许的项目片段将发送给所选服务。"))
            .addComponent(confirm).panel, BorderLayout.NORTH)
        field.accessibleContext.accessibleName = "API Key"
        field.document.onChange { load() }
        base.document.onChange { field.text = ""; load() }
        provider.addActionListener {
            val p = provider.selectedItem as Backend
            base.isEditable = p != Backend.DEEPSEEK
            base.text = p.base
        }
        for (picker in listOf(chat, fill)) picker.refresh.addActionListener { load(true) }
        field.addActionListener { if (confirm.isEnabled) confirm.doClick() else load(true) }
        confirm.addActionListener {
            if (settings().configured) return@addActionListener
            val c = Config(profile(chat.id), profile(fill.id), enabled = fill.id.isNotEmpty(), configured = true)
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
