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
                text = (v as? Effort)?.label ?: if (isEnabled) "重选" else "默认"
                border = JBUI.Borders.empty(2, 4)
                return this
            }
        }
        addActionListener {
            val level = selectedItem as? Effort ?: return@addActionListener
            if (!resetting) onPick(level)
        }
    }

    fun reset(e: Endpoint, info: ModelInfo? = null) {
        isVisible = e.model != AUTO_MODEL
        val levels = e.chatEfforts(info)
        setLevels(levels, e.effort)
        toolTipText = when {
            levels.isNotEmpty() && selectedIndex < 0 -> "原档位已不可用，请重新选择思考深度"
            isEnabled -> "思考深度 · 仅影响下一次问答或编辑，较高档位可能增加等待时间和费用"
            else -> "当前模型只提供一个已知档位"
        }
    }

    fun setLevels(levels: List<Effort>, selected: Effort) {
        resetting = true
        model = DefaultComboBoxModel(levels.toTypedArray())
        if (selected in levels) selectedItem = selected else selectedIndex = -1
        isEnabled = levels.isNotEmpty() && (levels.size > 1 || selected !in levels)
        resetting = false
    }
}

class ModelPicker(private val fill: Boolean) : JPanel(BorderLayout(4, 0)) {
    private var loadedAt: Long? = null
    private var reopen = false
    private val combo = object : ComboBox<ModelInfo>() {
        override fun getMinimumPopupWidth() = JBUI.scale(380)
        override fun setPopupVisible(visible: Boolean) {
            val loaded = loadedAt
            if (visible && loaded != null && System.nanoTime() - loaded >= Catalog.CACHE_NANOS) {
                reopen = true
                refresh.doClick(0)
                return
            }
            if (visible) {
                // Keep the native wheel/trackpad handler active without painting over the capability icons.
                val pane = SwingUtilities.getAncestorOfClass(JScrollPane::class.java, popup?.list) as? JScrollPane
                pane?.verticalScrollBar?.preferredSize = java.awt.Dimension()
            }
            super.setPopupVisible(visible)
        }
    }
    val verify = JButton("短测…").apply {
        isVisible = false
        toolTipText = "测试模型响应，不影响目录，可能产生费用"
    }
    val refresh = JButton(AllIcons.Actions.Refresh).apply {
        toolTipText = "刷新模型列表"
        accessibleContext.accessibleName = toolTipText
        isContentAreaFilled = false
        preferredSize = JBUI.size(26,26)
        border = JBUI.Borders.empty(4)
    }
    private var loading: Job? = null
    private var resetting = false
    val selected get() = combo.selectedItem as? ModelInfo
    val id get() = selected?.id.orEmpty()
    val acceptsImages get() = if (id == AUTO_MODEL) available.any { it.acceptsImages == true }
        else (combo.selectedItem as? ModelInfo)?.acceptsImages
    var available: List<ModelInfo> = emptyList()
        private set
    var onPick: (String) -> Unit = {}
    var onSelectionChanged: () -> Unit = {}
    var status: (String) -> Unit = { combo.toolTipText = it }

    init {
        combo.accessibleContext.accessibleName = if (fill) "行内补全模型" else "对话模型"
        ComboboxSpeedSearch.installSpeedSearch(combo) { it.name + " " + it.id }
        combo.minimumSize = JBUI.size(54, 26)
        combo.prototypeDisplayValue = ModelInfo("DeepSeek Flash")
        combo.renderer = ModelRenderer(fill)
        combo.addActionListener {
            if (!resetting && id.isNotEmpty()) { updateHint(); onSelectionChanged(); onPick(id) }
        }
        add(combo)
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(verify)
            add(refresh, BorderLayout.EAST)
        }, BorderLayout.EAST)
    }

    fun verifyModels(scope: CoroutineScope, endpoint: Endpoint, overrideKey: String?, reload: () -> Unit) {
        if (endpoint.backend != Backend.OPENROUTER || !verify.isEnabled) return
        val requested = JOptionPane.showInputDialog(this,
            "指定模型 ID（逗号分隔），留空测试符合价格条件的前 6 个。\n" +
            "最多 6 个，输入 ≤ $2、输出 ≤ $8 / 百万 Token。\n" +
            "每个模型发送一次合成短消息，请求限制为 48 Token，实际输出可能超出并计费。\n不会发送项目内容。",
            "OpenRouter 模型短测", JOptionPane.PLAIN_MESSAGE) ?: return
        val ids = requested.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
        if (requested.isNotBlank() && ids.isEmpty()) {
            status("请输入有效模型 ID。")
            return
        }
        verify.isEnabled = false
        status("正在验证模型…")
        scope.launch {
            try {
                val result = Catalog.verify(endpoint, overrideKey ?: Keys.read(endpoint), ids)
                reload()
                JOptionPane.showMessageDialog(this@ModelPicker, result, "模型验证", JOptionPane.INFORMATION_MESSAGE)
            } catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) {
                reload()
                JOptionPane.showMessageDialog(this@ModelPicker, problem(ex), "模型验证", JOptionPane.WARNING_MESSAGE)
            } finally { verify.isEnabled = true }
        }
    }
    private fun updateHint() {
        val item = combo.selectedItem as? ModelInfo
        combo.toolTipText = when {
            item == null -> null
            !fill -> item.description()
            item.chatFill -> "${item.id} · 通过对话接口补全光标前后的代码" + if (item.publicCatalog) " · 公共目录，权限未核实" else ""
            item.fim == true -> "${item.id} · 原生前后缀补全"
            else -> "${item.id} · 前后缀补全能力未验证"
        }
    }
    fun setChoices(entries: List<ModelInfo>, preferred: String, preserve: Boolean = false, accountOnly: Boolean = false): Int {
        loadedAt = if (entries.isNotEmpty() || accountOnly) System.nanoTime() else null
        val items = entries.filter { it.id != AUTO_MODEL && (!fill || it.canFill) }
        available = items
        val automatic = ModelInfo(AUTO_MODEL, "自动")
        val public = entries.any { it.publicCatalog }
        val menu = if (!fill && !public && items.isNotEmpty()) listOf(automatic) + items else items
        val selected = menu.find { it.id == preferred } ?: when {
            public || accountOnly && preferred.isNotBlank() -> null
            !fill && preferred == AUTO_MODEL && preserve -> automatic
            preserve && preferred.isNotBlank() && entries.none { it.id == preferred } -> ModelInfo(preferred)
            else -> items.firstOrNull()
        }
        resetting = true
        combo.model = DefaultComboBoxModel((if (selected != null && selected !in menu) listOf(selected) + menu else menu).toTypedArray())
        combo.selectedItem = selected
        updateHint()
        resetting = false
        onSelectionChanged()
        if (loadedAt != null && reopen) {
            reopen = false
            if (items.isNotEmpty() && combo.isShowing && combo.isFocusOwner) combo.showPopup()
        }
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
        else if (!preserve) setChoices(emptyList(), preferred, preserve = true)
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
                // Warm the bundled matrix off the UI thread before the first automatic choice.
                if (!fill) withContext(Dispatchers.Default) { RouteEvidence.bundled }
                ensureActive()
                val count = setChoices(models, preferred, preserve, accountOnly)
                status(when {
                    models.isEmpty() && accountOnly -> "OpenRouter 目录中没有聊天模型。"
                    models.isEmpty() -> "服务返回了空列表，请核对模型权限。"
                    fill && count == 0 -> "当前目录无可用补全模型。"
                    models.first().publicCatalog -> "公共目录，账号权限未核实。请手动选模型。"
                    accountOnly && id.isBlank() -> "原模型不在当前账号可选目录，请重新选择。"
                    preserve && id.isNotBlank() && id != AUTO_MODEL && models.none { it.id == id } -> "已配置的模型未列出，请核对。"
                    accountOnly && fill -> "账号目录包含 $count 个对话式补全模型"
                    accountOnly -> "目录包含 $count 个聊天模型，实际权限以调用为准"
                    fill -> "可选 $count 个补全模型"
                    else -> "已获取 $count 个模型"
                })
            } catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) {
                ensureActive()
                setChoices(emptyList(), preferred, preserve, accountOnly)
                status(problem(ex))
            }
        }
    }
}
