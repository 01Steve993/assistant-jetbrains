package sandbox

import dev.luke.assistant.*

internal fun checkInput(json: String) {
    check("checkpoint" !in json && "checks" !in json)
}

internal fun prepare(policy: Policy, chats: List<Conversation>, config: Config) {
    check(policy.verification == VerifyMode.SMART)
    policy.verification = VerifyMode.BEFORE
    val first = chats.first().items.single()
    first.summary = Summary(listOf(first), config.forMode(false), "private-probe")
    val edit = chats.last().items.single()
    edit.checkpoint = "验证失败 · 等待审阅"
    val run = Attempt(RunSite.COPY, RunCommand("python", listOf("private-probe.py")),
        CheckResult(CheckState.FAILED, output = "private-probe"), 1)
    edit.execution = listOf(run)
    edit.metrics = edit.metrics!!.copy(checks = listOf(run.trace()))
}

internal fun checkOutput(chats: List<Conversation>, json: String) {
    check(chats.all { it.items.single().execution == null })
    check("checkpoint" in json && "checks" in json)
}
