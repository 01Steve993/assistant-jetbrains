import com.google.gson.Gson
import com.intellij.testFramework.LightVirtualFile
import dev.luke.assistant.*

private data class Turn(val prompt: String, val answer: String)
private data class Input(val prompt: String, val mode: String, val history: List<Turn>?,
                         val current: String?, val attachments: List<String>?)
private data class Offer(val id: String, val rates: TokenRates, val inputs: Set<String>,
                         val parameters: Set<String>, val context: Int, val outputLimit: Int, val efforts: List<Effort>)
private data class Batch(val base: String, val catalog: List<Offer>, val inputs: List<Input>)

fun main(args: Array<String>) {
    val evidence = RouteEvidence.parse(java.io.File(args.single()).readText())
    // No task IDs, labels, answers, cost or grade from individual attempts enter the router.
    val gson = Gson()
    val batch = gson.fromJson(System.`in`.bufferedReader(), Batch::class.java)
    require(batch.base == Backend.OPENROUTER.base)
    val pool = batch.catalog.map { offer ->
        ModelInfo(offer.id, tariff = Tariff("USD", "snapshot") { _, _ -> offer.rates },
            inputs = offer.inputs, parameters = offer.parameters, contextLength = offer.context,
            effortLevels = offer.efforts, maxCompletionTokens = offer.outputLimit)
    }
    val config = Config(chat = Profile(Backend.OPENROUTER, batch.base, pool.first().id))
    for (item in batch.inputs) {
        val edit = item.mode == "edit"
        val router = config.withModel(AUTO_MODEL, edit)
        val history = item.history.orEmpty().map {
            Exchange(it.prompt, it.answer, batch.base, AUTO_MODEL, emptyList(), edit, true)
        }
        val files = mutableMapOf<String, LightVirtualFile>()
        fun file(path: String) = files.getOrPut(path) { LightVirtualFile(path) }
        val input = RouteInput.from(edit, item.prompt, history,
            item.attachments.orEmpty().map { Attachment(file(it)) }, item.current?.let(::file))
        val route = router.decide(input, pool, RoutePolicy.ADAPTIVE, evidence)
        fun pick(t: RouteTarget) = mapOf("model" to t.endpoint.model, "effort" to t.endpoint.effort.name, "window" to t.window)
        println(gson.toJson(mapOf("first" to pick(route.first), "kind" to route.kind, "risk" to route.risk.name,
            "reason" to route.reason, "upgrades" to route.upgrades.mapValues { pick(it.value) })))
    }
}
