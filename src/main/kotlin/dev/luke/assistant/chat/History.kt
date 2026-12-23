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
                    val rounds: Int = 0, val reads: Int = 0)
data class Conversation(val id: String = UUID.randomUUID().toString(), val items: MutableList<Exchange> = mutableListOf(), var editing: Boolean = false) {
    override fun toString() = items.firstOrNull()?.prompt?.lineSequence()?.first()?.take(22) ?: "新会话"
}

class History(project: Project) {
    private val path = Path.of(PathManager.getSystemPath(), "assistant", project.locationHash + ".json")
    private val gson = Gson()
    suspend fun load(): List<Conversation> = withContext(Dispatchers.IO) {
        if (!Files.isRegularFile(path)) return@withContext emptyList()
        gson.fromJson(Files.readString(path), Array<Conversation>::class.java).toList()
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
