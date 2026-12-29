package dev.luke.assistant

import com.google.gson.Gson
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.project.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

data class Exchange(val prompt: String, val answer: String, val service: String, val model: String,
                    val files: List<String>, val edit: Boolean, val complete: Boolean,
                    val rounds: Int = 0, val reads: Int = 0, val metrics: TaskMetrics? = null)
data class Conversation(val id: String = UUID.randomUUID().toString(), val items: MutableList<Exchange> = mutableListOf(),
                        val editing: Boolean = false, var title: String? = null) {
    override fun toString() = title ?: "新会话"

    // Older sessions could alternate between questions and edits.
    fun byMode(): List<Conversation> = items.groupBy { it.edit }.map { (edit, turns) ->
        val first = turns.first()
        val original = first === items.first()
        copy(id = if (original) id else "$id-split", items = turns.toMutableList(), editing = edit,
            title = title?.takeIf { original } ?: localTitle(first.prompt, first.files.firstOrNull()))
    }.sortedByDescending { it.editing == editing }
}

fun shortTitle(value: String): String? = value.trim().trim('“', '”', '"', '#', '*', '`', ' ', '。')
    .replace("`", "").takeIf { it.length in 2..48 && it.none(Char::isISOControl) && '<' !in it }

fun localTitle(prompt: String, file: String?): String {
    val topic = prompt.trim().lineSequence().first()
        .replace(Regex("^(你好[，, ]*)?(麻烦|请|能否|帮我|请帮我|我想要?|可以帮我)+"), "")
        .substringBefore('，').substringBefore('。').trim().trimEnd('？', '?')
    val subject = if (file == null) topic else topic.replace("当前文件", file.substringAfterLast('/'))
    return shortTitle(subject.take(36)) ?: "项目讨论"
}

class History(project: Project) {
    private val path = Path.of(PathManager.getSystemPath(), "assistant", project.locationHash + ".json")
    private val gson = Gson()
    suspend fun load(): List<Conversation> = withContext(Dispatchers.IO) {
        if (!Files.isRegularFile(path)) return@withContext emptyList()
        gson.fromJson(Files.readString(path), Array<Conversation>::class.java).flatMap { it.byMode() }
    }
    suspend fun save(sessions: List<Conversation>) {
        val copy = sessions.filter { it.items.isNotEmpty() }.map { it.copy(items = it.items.toMutableList()) }
        withContext(Dispatchers.IO) {
            if (copy.isEmpty()) {
                Files.deleteIfExists(path)
            } else {
                Files.createDirectories(path.parent)
                val tmp = Files.createTempFile(path.parent, "session-", ".tmp")
                try {
                    Files.writeString(tmp, gson.toJson(copy))
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } finally { Files.deleteIfExists(tmp) }
            }
        }
    }
}

object Messages {
    fun plan(history: List<Exchange>, e: Endpoint, sources: List<String>, prompt: String, refs: List<String>,
             system: String, edit: Boolean): List<Turn> {
        val request = (refs + "用户要求\n" + prompt).joinToString("\n\n")
        var budget = 16000 - Context.units(system + request)
        if (budget < 0) throw ServiceProblem("请求过长，请缩小范围或减少附件。")
        val prior = mutableListOf<Turn>()
        for (x in history.asReversed()) {
            if (x.service != e.base || !x.complete || !sources.containsAll(x.files) || x.edit != edit) break
            budget -= Context.units(x.prompt + x.answer)
            if (budget < 0) break
            prior.add(0, Turn("assistant", x.answer))
            prior.add(0, Turn("user", x.prompt))
        }
        return listOf(Turn("system", system)) + prior + Turn("user", request)
    }
}
