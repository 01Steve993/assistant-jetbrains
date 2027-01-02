package sandbox

import com.google.gson.Gson
import com.intellij.testFramework.LightVirtualFile
import dev.luke.assistant.*

// Only user-visible inputs and the service catalog cross into this process.
private data class HistoryPair(val prompt: String, val answer: String)
private data class Prompt(val mode: String, val prompt: String, val history: List<HistoryPair>?,
                          val current: String?, val attachments: List<String>?)
private data class Offer(val id: String, val rates: TokenRates, val inputs: Set<String>, val parameters: Set<String>,
                         val context: Int?, val outputLimit: Int?, val efforts: List<Effort>)
private data class Directory(val base: String, val catalog: List<Offer>)
private data class Batch(val directories: List<Directory>, val tasks: List<Prompt>)

fun main() {
    val gson = Gson()
    val batch = gson.fromJson(System.`in`.bufferedReader(), Batch::class.java)
    require(batch.tasks.size == 136 && batch.directories.size == 3)
    for (directory in batch.directories) {
        val backend = listOf(Backend.COMPATIBLE, Backend.DEEPSEEK, Backend.OPENROUTER).single { it.base == directory.base }
        val models = directory.catalog.map {
            ModelInfo(it.id, tariff = Tariff("USD", "snapshot") { _, _ -> it.rates },
                inputs = it.inputs, parameters = it.parameters, contextLength = it.context,
                effortLevels = it.efforts, maxCompletionTokens = it.outputLimit)
        }
        val choices = if (backend == Backend.COMPATIBLE) Catalog.openAIModels(models) else models
        val config = Config(chat = Profile(backend, directory.base, choices.first().id))
        for (task in batch.tasks) {
            val edit = task.mode == "edit"
            val history = task.history.orEmpty().map {
                Exchange(it.prompt, it.answer, directory.base, AUTO_MODEL, emptyList(), edit, true)
            }
            val files = mutableMapOf<String, LightVirtualFile>()
            fun file(path: String) = files.getOrPut(path) { LightVirtualFile(path) }
            val input = RouteInput.from(edit, task.prompt, history, task.attachments.orEmpty().map { Attachment(file(it)) },
                task.current?.let(::file))
            val auto = config.withModel(AUTO_MODEL, edit)
            val result = auto.decide(input, choices)
            check(auto.decide(input, choices.reversed()) == result)
            check(config.decide(input, choices).let { it.endpoint.model == choices.first().id && it.upgrades.isEmpty() })
            val less = choices.filterNot { it.id == result.endpoint.model }
            val reduced = auto.decide(input, less)
            for (route in listOf(result, reduced)) {
                val pool = if (route === result) choices else less
                check(route.upgrades.isEmpty() || route.risk == Risk.HIGH)
                for (target in route.upgrades.values + route.first) {
                    val e = target.endpoint
                    check(e.base == directory.base && e.model in pool.map { it.id })
                    check(e.effort in e.chatEfforts(target.model))
                }
            }
            println(gson.toJson(mapOf("first" to result.endpoint.model, "effort" to result.endpoint.effort.name,
                "kind" to result.kind, "risk" to result.risk.name, "unavailable" to reduced.endpoint.model,
                "backups" to result.upgrades.mapValues { it.value.endpoint.model })))
        }
    }
}
