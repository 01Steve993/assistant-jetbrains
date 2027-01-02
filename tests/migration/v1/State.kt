package sandbox

import dev.luke.assistant.*
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path

private val test = RunCommand("python3", listOf("-m", "unittest", "discover"))

internal fun prepare(policy: Policy, chats: List<Conversation>, config: Config) {
    check(policy.verification == VerifyMode.SMART)
    policy.verification = VerifyMode.BEFORE
    val first = chats.first().items.single()
    first.summary = Summary(listOf(first), config.forMode(false), "private-probe")
    val edit = chats.last().items.single()
    edit.checkpoint = "验证失败 · 等待审阅"
    val run = Attempt(RunSite.COPY, test,
        CheckResult(CheckState.FAILED, output = "private-probe"), 1)
    edit.execution = listOf(run)
    edit.metrics = edit.metrics!!.copy(checks = listOf(run.trace()))
}

internal fun checkRestored(chats: List<Conversation>) {
    for (chat in chats) {
        val item = chat.items.single()
        check(item.summary == null && item.execution == null && item.references == null)
    }
}

internal fun checkOutput(root: Path, chats: List<Conversation>, json: String) {
    check("checkpoint" in json && "checks" in json && "unittest" !in json)
    check(chats.last().items.single().checkpoint == "验证失败 · 等待审阅")
    val project = Files.createDirectory(root.resolve("fixture"))
    val runner = VerificationRunner(root.resolve("runs"))
    var prompted = false
    val result = runBlocking {
        runner.run(test, RunSite.COPY, { ProjectImage.capture(project) }, { true }) {
            check(it.reusable)
            prompted = true
            RunApproval.DENY
        }
    }
    check(prompted && result.state == CheckState.DENIED && result.exitCode == null)
}
