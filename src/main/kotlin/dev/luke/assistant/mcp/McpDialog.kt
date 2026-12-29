package dev.luke.assistant

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.ui.FormBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Component
import java.io.IOException
import javax.swing.*

fun showMcpDialog(project: Project, parent: Component, scope: CoroutineScope) {
    val service = project.service<McpServer>()
    val title = "CodeTwill · 只读 MCP 服务"
    if (service.connection == null && JOptionPane.showOptionDialog(parent,
            "仅允许持有临时令牌的本机客户端检索此项目中已保存的文件。\n" +
            "将遵守项目排除规则。客户端可能把代码发给外部模型，请只连接受信任的客户端。\n" +
            "关闭项目或手动停止后，令牌立即失效。", title,
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, null, arrayOf("开启此项目的服务", "取消"), "取消")
        != JOptionPane.OK_OPTION) return
    scope.launch {
        val connection = try {
            service.connection ?: withContext(Dispatchers.IO) { service.start() }
        } catch (ex: ServiceProblem) {
            JOptionPane.showMessageDialog(parent, ex.message, title, JOptionPane.WARNING_MESSAGE)
            return@launch
        } catch (_: IOException) {
            JOptionPane.showMessageDialog(parent, "无法监听本机端口。", title, JOptionPane.ERROR_MESSAGE)
            return@launch
        }
        val panel = FormBuilder.createFormBuilder()
            .addComponent(JLabel("正在运行 · Streamable HTTP · 仅本机"))
            .addLabeledComponent("地址", JTextField(connection.url, 28).apply { isEditable = false })
            .addLabeledComponent("临时令牌", JPasswordField(connection.token, 28).apply {
                isEditable = false
                putClientProperty("JPasswordField.cutCopyAllowed", true)
                toolTipText = "全选并复制。请勿将令牌提交到代码仓库。"
            })
            .addComponent(JLabel("全选并复制令牌，用于客户端的 Bearer 认证。仅此项目会话有效。")).panel
        if (JOptionPane.showOptionDialog(parent, panel, title, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, arrayOf("停止服务", "保持运行"), "保持运行") == 0) {
            withContext(Dispatchers.IO) { service.stop() }
        }
    }
}
