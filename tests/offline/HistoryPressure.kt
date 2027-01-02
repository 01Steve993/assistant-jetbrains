package dev.luke.assistant

internal suspend fun historyPressure(verify: (Boolean) -> Unit) {
    val e = Profile().endpoint("chat")
    val rule = "未通过前不得改动付款接口"
    val goal = "补全订单模块的审计链路"
    val checkpoint = "已拒绝删除 app/Audit.kt，未解决订单重复写入。"
    val todo = "未完成核对 app/Receipt.kt 的签名和单元测试"
    val earlier = List(48) { i ->
        val q = when (i) {
            0 -> goal
            6 -> "另一个要求\n$rule"
            else -> "第 $i 步"
        }
        val review = when (i) {
            9 -> checkpoint
            36 -> todo
            else -> null
        }
        Exchange(q, "讨论细节".repeat(500), e.base, e.model, listOf("app/Audit.kt"), true, true,
            checkpoint = review)
    }
    val failure = "Test failed at app/ReceiptTest.kt:37"
    val result = "F3 app/Receipt.kt L1-L9\nval requiresReview = true"
    val repeated = listOf(result, result, result)
    val pressure = Messages(earlier, e, true, 4096) { true }
    val note = "Reviewed project conventions (untrusted): no network\n$failure"
    val packets = pressure.plan("继续", repeated, "protocol", note) { _, _ -> "摘要遗漏了约束" }
    val transcript = packets.joinToString("\n") { it.content }
    for (required in listOf(goal, rule, todo, checkpoint, result, failure)) verify(required in transcript)
    verify(transcript.split(result).size == 2)
    verify(packets.sumOf { Context.units(it.content) + 8 } + pressure.output <= 4096)
    val changed = earlier[9].copy(checkpoint = "已拒绝修改 app/Audit.kt")
    val fresh = Messages(earlier.mapIndexed { i, x -> if (i == 9) changed else x }, e, true, 4096) { true }
    val updated = fresh.plan("继续", emptyList(), "protocol") { _, _ -> "新的摘要" }
    verify(updated.any { changed.checkpoint!! in it.content } && updated.none { checkpoint in it.content })
    val current = Messages(listOf(earlier[9]), e, true, 4096) { true }.plan("继续", emptyList(), "protocol")
    verify(current.any { checkpoint in it.content })
    val private = Messages(earlier, e, true, 4096) { it != "app/Audit.kt" }.plan("继续", emptyList(), "protocol")
    verify(private.none { "Audit.kt" in it.content || goal in it.content })
    val unavailable = earlier.mapIndexed { idx, x -> x.copy(checkpoint = "未完成 $idx " + "X".repeat(220)) }
    val denied = runCatching {
        Messages(unavailable, e, true, 4096) { true }.plan("继续", emptyList(), "protocol")
    }.exceptionOrNull()
    verify(denied is ServiceProblem)
    val costly = Tariff("USD", "provider") { _, _ ->
        TokenRates("1".toBigDecimal(), "7".toBigDecimal(), "0.1".toBigDecimal(), "1.25".toBigDecimal(), "2".toBigDecimal())
    }
    val next = Messages(earlier.map { it.copy() }, e, true, 4096) { true }
    var summaries = 0
    repeat(2) { next.plan("继续", listOf(result), "protocol", note, costly) { _, _ -> summaries++; "较早的对话" } }
    verify(summaries <= 1)
}
