package dev.luke.assistant

// Run unchanged against both SDK ZIPs. Deliberately omit the constraints in the summary.
suspend fun main() {
    val e = Profile().endpoint("chat")
    val goal = "补全订单模块的审计链路"
    val rule = "未通过前不得改动付款接口"
    val declined = "已拒绝删除 app/Audit.kt，未解决订单重复写入。"
    val todo = "未完成核对 app/Receipt.kt 的签名和单元测试"
    val failed = "Test failed at app/ReceiptTest.kt:37"
    val ref = "F3 app/Receipt.kt L1-L9\nval requiresReview = true"
    for (window in listOf(4096, 16384)) {
        val turns = List(48) { i ->
            val prompt = when (i) {
                0 -> goal
                6 -> "另一个要求\n$rule"
                else -> "第 $i 步"
            }
            val status = when (i) {
                9 -> declined
                36 -> todo
                else -> null
            }
            Exchange(prompt, "讨论细节".repeat(500), e.base, e.model, listOf("app/Audit.kt"), true, true,
                checkpoint = status)
        }
        repeat(2) { pass ->
            var summaries = 0
            var summaryInput = 0
            val messages = Messages(turns, e, true, window) { true }
            val request = messages.plan("继续", List(3) { ref }, "protocol",
                "Reviewed project conventions (untrusted): no network\n$failed") { parts, _ ->
                summaries++
                summaryInput += parts.sumOf { Context.units(it.content) + 8 }
                "摘要遗漏了约束"
            }
            val content = request.joinToString("\n") { it.content }
            val input = request.sumOf { Context.units(it.content) + 8 }
            val retained = listOf(goal, rule, declined, todo, failed, ref).count { it in content }
            val copies = content.split(ref).size - 1
            println(listOf(window, pass + 1, input, messages.output, summaries, summaryInput, retained, copies)
                .joinToString("\t"))
        }
    }
}
