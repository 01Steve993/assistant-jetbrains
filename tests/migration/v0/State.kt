package sandbox

import dev.luke.assistant.*
import java.nio.file.Path

internal fun prepare(policy: Policy, chats: List<Conversation>, config: Config) {
    check(!policy.enabled)
    val first = chats.first().items.single()
    first.summary = Summary(first, 1, config.forMode(false).model, "private-probe")
}

internal fun checkOutput(root: Path, chats: List<Conversation>, json: String) {
    check(chats.size == 2 && "checkpoint" !in json && "checks" !in json)
}

internal fun checkRestored(chats: List<Conversation>) = check(chats.all { it.items.single().summary == null })
