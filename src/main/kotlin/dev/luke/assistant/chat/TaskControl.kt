package dev.luke.assistant

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.fileEditor.FileDocumentManager
import javax.swing.text.StyledDocument

internal data class TaskProgress(val status: String, val checkpoint: String)

// Freeze the prompt before interpreting any model output. A late edit stays in the composer.
internal class TaskControl(initial: String, val update: (TaskControl, TaskProgress) -> Unit = { _, _ -> }) {
    @Volatile var prompt = initial
        private set
    @Volatile var accepting = false
        private set

    @Synchronized fun beginRequest(moreRounds: Boolean) {
        accepting = moreRounds
    }

    @Synchronized fun offer(text: String): Boolean {
        if (!accepting || text.isBlank()) return false
        prompt += "\n\n补充要求\n${text.trim()}"
        return true
    }

    @Synchronized fun finishRequest(): String {
        accepting = false
        return prompt
    }

    fun snapshot(metrics: TaskMetrics, limit: Int, checks: List<Attempt>, inFlight: Boolean): TaskProgress {
        val facts = mutableListOf("${metrics.rounds} 轮已有记录")
        if (metrics.toolCalls > 0) facts += "工具 ${metrics.toolCalls} 次"
        checks.lastOrNull()?.result?.let { facts += "上次验证${it.state.label}" }
        val n = metrics.rounds + if (inFlight) 1 else 0
        val fees = if (metrics.rounds == 0) {
            if (inFlight) " · 待回执" else ""
        } else " · " + subtotal(metrics.traces) + if (inFlight) " + 待回执" else ""
        val checkpoint = facts.joinToString(" · ") + "。任务中断，未恢复执行。请先核对外部操作与工程状态。"
        return TaskProgress("$n/$limit$fees", checkpoint)
    }
}

// The queue is local to a conversation. Its entries and permissions are never serialized.
internal data class QueuedPrompt(
    val text: String, val links: List<CodeReference>, val current: VirtualFile?, val pins: List<Attachment>,
    val endpoint: Endpoint, val policy: Policy, val credentials: Long, val draft: StyledDocument
) {
    private fun stamp(file: VirtualFile) = FileDocumentManager.getInstance().getCachedDocument(file)?.modificationStamp
        ?: file.modificationStamp
    private val versions = (links.map { it.attachment.file } + pins.map { it.file } + listOfNotNull(current))
        .associateWith { it.path to stamp(it) }
    fun valid() = versions.all { (file, revision) -> file.isValid && file.path == revision.first && stamp(file) == revision.second }
}

internal class TaskQueue {
    private val pending = ArrayDeque<QueuedPrompt>()
    private var paused = false
    val head get() = pending.firstOrNull()
    val size get() = pending.size
    val ready get() = pending.isNotEmpty() && !paused
    fun add(value: QueuedPrompt) {
        if (pending.isEmpty()) paused = false
        pending.addLast(value)
    }
    fun removeFirst() = pending.removeFirst()
    fun pause() { paused = true }
}

// No proposal, command arguments, authorization, pasted files or partial answer go into this snapshot.
internal fun Conversation.interrupted(turn: Exchange) = copy(items = (items + turn).toMutableList())
