package dev.luke.assistant

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.swing.*

private const val ADDRESS = "dev.luke.assistant.mcpAddress"

internal suspend fun chooseExternalTools(project: Project, parent: JComponent): String {
    val tools = project.service<ExternalTools>()
    val preferences = PropertiesComponent.getInstance(project)
    val address = JBTextField(preferences.getValue(ADDRESS, "http://127.0.0.1:8000/mcp"), 32)
    val secret = JPasswordField(20)
    val panel = FormBuilder.createFormBuilder()
        .addComponent(JLabel("仅连接可信的本机服务。列出工具不会运行工具。"))
        .addLabeledComponent("本机地址", address)
        .addLabeledComponent("独立 Bearer 令牌", secret)
        .addComponent(JLabel("留空沿用该地址已存令牌。没有令牌时匿名连接。")).panel
    val title = "CodeTwill · 外部 MCP 工具"
    val option = JOptionPane.showOptionDialog(parent, panel, title, JOptionPane.OK_CANCEL_OPTION,
        JOptionPane.PLAIN_MESSAGE, null, arrayOf("列出工具", "移除令牌", "取消"), "列出工具")
    val url = address.text.trim()
    val password = secret.password
    secret.text = ""
    if (option == 1) {
        password.fill('\u0000')
        tools.forget(url)
        preferences.unsetValue(ADDRESS)
        return "已断开本项目连接并移除该地址的 MCP 令牌。"
    }
    if (option != 0) {
        password.fill('\u0000')
        return "已取消连接。"
    }
    val connected = tools.connect(url, String(password).also { password.fill('\u0000') }) { items, target ->
        withContext(Dispatchers.EDT) {
            val choices = JList(items.map { it.name }.toTypedArray()).apply {
                visibleRowCount = minOf(6, items.size)
                accessibleContext.accessibleName = "允许编辑任务请求的工具"
            }
            val details = JBTextArea(6, 30).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                accessibleContext.accessibleName = "即将共享的工具说明与参数定义"
            }
            choices.addListSelectionListener {
                details.text = choices.selectedIndices.joinToString("\n\n") { i ->
                    val item = items[i]
                    item.name + "\n" + item.description + "\n" + item.schema.toString()
                }
                details.caretPosition = 0
            }
            val selection = FormBuilder.createFormBuilder()
                .addComponent(JLabel("选择本项目本次打开期间可请求的工具（可多选）"))
                .addComponent(JBScrollPane(choices))
                .addComponent(JBScrollPane(details))
                .addComponent(JLabel("仅编辑模式向以下服务共享选中工具的说明和参数定义。"))
                .addComponent(JBTextField(target.base).apply { isEditable = false })
                .addComponent(JLabel("调用工具和发送结果分别确认。")).panel.apply {
                    preferredSize = JBUI.size(424, preferredSize.height)
                }
            if (JOptionPane.showConfirmDialog(parent, selection, title, JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) choices.selectedIndices.map(items::get)
            else emptyList()
        }
    }
    if (!connected) return "未选择工具，外部 MCP 已关闭。"
    preferences.setValue(ADDRESS, url)
    return "已连接本机 MCP，仅编辑任务可请求选中的工具。"
}
