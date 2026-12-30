package dev.luke.assistant

import com.intellij.icons.AllIcons
import com.intellij.ui.ComboboxSpeedSearch
import com.intellij.openapi.ui.ComboBox
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.*
import java.awt.BorderLayout
import java.awt.Component
import javax.swing.*

fun javax.swing.text.Document.onChange(block: () -> Unit) = addDocumentListener(object : com.intellij.ui.DocumentAdapter() {
    override fun textChanged(event: javax.swing.event.DocumentEvent) = block()
})

class EffortPicker(onPick: (Effort) -> Unit) : ComboBox<Effort>() {
    private var resetting = false

    init {
        getAccessibleContext().accessibleName = "思考深度"
        preferredSize = JBUI.size(72, 28)
        renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(l: JList<*>, v: Any?, i: Int, selected: Boolean, focus: Boolean): Component {
                super.getListCellRendererComponent(l, v, i, selected, focus)
                val level = v as? Effort ?: return this
                text = level.label
                border = JBUI.Borders.empty(2, 4)
                return this
            }
        }
        addActionListener {
            val level = selectedItem as? Effort ?: return@addActionListener
            if (!resetting) onPick(level)
        }
    }

    fun reset(e: Endpoint) {
        val levels = e.efforts
        setLevels(levels, e.effort)
        toolTipText = if (isEnabled) "思考深度 · 仅影响下一次问答或编辑，较高档位可能增加等待时间和费用"
            else "当前模型未提供已知的思考档位，使用模型默认值"
    }

    fun setLevels(levels: List<Effort>, selected: Effort) {
        resetting = true
        model = DefaultComboBoxModel(levels.toTypedArray())
        if (selected in levels) selectedItem = selected
        isEnabled = levels.size > 1
        resetting = false
    }
}

class ModelPicker(private val fill: Boolean) : JPanel(BorderLayout(4, 0)) {
    private val combo = ComboBox<ModelInfo>()
    val refresh = JButton(AllIcons.Actions.Refresh).apply {
        toolTipText = "刷新模型列表"
        accessibleContext.accessibleName = toolTipText
        isContentAreaFilled = false
        preferredSize = JBUI.size(26,26)
        border = JBUI.Borders.empty(4)
    }
    private var loading: Job? = null
    private var resetting = false
    val id get() = (combo.selectedItem as? ModelInfo)?.id.orEmpty()
    var onPick: (String) -> Unit = {}
    var onSelectionChanged: () -> Unit = {}
    var status: (String) -> Unit = { combo.toolTipText = it }

    init {
        combo.accessibleContext.accessibleName = if (fill) "行内补全模型" else "对话模型"
        ComboboxSpeedSearch.installSpeedSearch(combo) { it.name + " " + it.id }
        combo.minimumSize = JBUI.size(54, 26)
        combo.prototypeDisplayValue = ModelInfo("DeepSeek Flash")
        combo.renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(l: JList<*>, v: Any?, i: Int, selected: Boolean, focus: Boolean): Component {
                super.getListCellRendererComponent(l, v, i, selected, focus)
                val item = v as? ModelInfo
                text = item?.name ?: "选择模型"
                if (item != null && i >= 0 && item.id != item.name) text += "  ·  " + item.id
                if (item != null && fill && item.fim == null && !item.chatFill) text += " · 未验证"
                border = JBUI.Borders.empty(2, 5)
                return this
            }
        }
        combo.addActionListener {
            if (!resetting && id.isNotEmpty()) { updateHint(); onSelectionChanged(); onPick(id) }
        }
        add(combo)
        add(refresh, BorderLayout.EAST)
    }
    private fun updateHint() {
        val item = combo.selectedItem as? ModelInfo
        combo.toolTipText = when {
            item == null -> null
            !fill -> item.id
            item.chatFill -> "${item.id} · 通过对话接口补全光标前后的代码"
            item.fim == true -> "${item.id} · 原生前后缀补全"
            else -> "${item.id} · 前后缀补全能力未验证"
        }
    }
    fun setChoices(entries: List<ModelInfo>, preferred: String, preserve: Boolean = false, accountOnly: Boolean = false): Int {
        val items = if (fill) entries.filter { it.canFill } else entries
        val selected = items.find { it.id == preferred } ?: when {
            accountOnly && preferred.isNotBlank() -> null
            preserve && preferred.isNotBlank() && entries.none { it.id == preferred } -> ModelInfo(preferred)
            else -> items.firstOrNull()
        }
        resetting = true
        combo.model = DefaultComboBoxModel((if (selected != null && selected !in items) listOf(selected) + items else items).toTypedArray())
        combo.selectedItem = selected
        updateHint()
        resetting = false
        onSelectionChanged()
        return items.size
    }
    fun reset(value: String) {
        loading?.cancel()
        setChoices(emptyList(), value, true)
    }
    fun load(scope: CoroutineScope, endpoint: Endpoint, overrideKey: String? = null,
             force: Boolean = false, preserve: Boolean = true) {
        loading?.cancel()
        val accountOnly = endpoint.backend == Backend.OPENROUTER
        val preferred = id.ifBlank { endpoint.model }
        if (accountOnly) setChoices(emptyList(), "")
        loading = scope.launch {
            if (!force) delay(550)
            try {
                endpoint.modelsUri()
                val key = overrideKey ?: Keys.read(endpoint)
                if (key.isEmpty() && endpoint.requiresKey) {
                    status("请填写 API Key。")
                    return@launch
                }
                status("正在获取模型…")
                val models = Catalog.list(endpoint, key, force)
                ensureActive()
                val count = setChoices(models, preferred, preserve, accountOnly)
                status(when {
                    models.isEmpty() -> "服务返回了空列表，请核对模型权限。"
                    fill && count == 0 -> "当前目录无可用补全模型。"
                    accountOnly && id.isBlank() -> "原模型不在当前密钥的目录中，请重新选择。"
                    preserve && id.isNotBlank() && models.none { it.id == id } -> "已配置的模型未列出，请核对。"
                    fill -> "可选 $count 个补全模型"
                    else -> "已获取 $count 个模型"
                })
            } catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) { status(problem(ex)) }
        }
    }
}
