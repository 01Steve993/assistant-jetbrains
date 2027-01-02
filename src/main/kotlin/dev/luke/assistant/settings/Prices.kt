package dev.luke.assistant

import com.intellij.openapi.components.service
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import java.awt.Component
import javax.swing.*

data class PriceFields(var input: String = "", var output: String = "", var cached: String = "",
                       var write: String = "", var write12h: String = "") {
    fun rates(): TokenRates? {
        val amount = Regex("""[0-9]{1,7}(\.[0-9]{1,8})?""")
        if (!amount.matches(input) || !amount.matches(output) ||
            listOf(cached, write, write12h).any { it.isNotEmpty() && !amount.matches(it) } ||
            write12h.isNotEmpty() && write.isEmpty()) return null
        return TokenRates(input.toBigDecimal(), output.toBigDecimal(), cached.toBigDecimalOrNull(),
            write.toBigDecimalOrNull(), write12h.toBigDecimalOrNull())
    }
}

internal fun showPrices(parent: Component, endpoint: Endpoint) {
    val previous = settings().priceFor(endpoint) ?: PriceFields()
    val input = JBTextField(previous.input, 12)
    val output = JBTextField(previous.output, 12)
    val cached = JBTextField(previous.cached, 12)
    val write = JBTextField(previous.write, 12)
    val write12h = JBTextField(previous.write12h, 12)
    val form = FormBuilder.createFormBuilder()
        .addComponent(JLabel("${endpoint.currency} / 百万 tokens   ·   " + endpoint.model).apply { putClientProperty("html.disable", true) })
        .addLabeledComponent("输入（未命中）", input)
        .addLabeledComponent("输出", output)
        .addLabeledComponent("缓存命中", cached)
        .addLabeledComponent("缓存写入（默认）", write)
        .addLabeledComponent("缓存写入（12 小时）", write12h)
        .addComponent(JLabel("命中留空按普通输入算。写入请填完整单价，缺价时费用未知。"))
        .addComponent(JLabel("服务商返回费用优先。全部清空恢复自动计价。"))
    val panel = form.panel
    while (JOptionPane.showConfirmDialog(parent, panel, "当前模型单价", JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
        val value = PriceFields(input.text.trim(), output.text.trim(), cached.text.trim(), write.text.trim(),
            write12h.text.trim()).takeUnless { it == PriceFields() }
        if (value != null && value.rates() == null) {
            JOptionPane.showMessageDialog(parent, "输入和输出必填，单价为非负数，最多 8 位小数。填写 12 小时单价时请同时填写默认写入单价。")
            continue
        }
        service<Settings>().loadState(settings().withPrice(endpoint, value))
        break
    }
}
