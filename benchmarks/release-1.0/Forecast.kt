import com.google.gson.Gson
import com.google.gson.JsonParser
import com.intellij.testFramework.LightVirtualFile
import dev.luke.assistant.*
import java.io.File

/** Reuse the SDK's policy offline. No client, project, API key, expected answers or inferred labels. */
fun main(args: Array<String>) {
    val catalog = JsonParser.parseString(File(args[0]).readText()).asJsonObject
    val models = catalog.getAsJsonArray("catalog").map { item ->
        val row = item.asJsonObject
        val rate = row.getAsJsonObject("rates")
        val rates = TokenRates(rate["input"].asBigDecimal, rate["output"].asBigDecimal, rate["cachedInput"]?.asBigDecimal)
        fun names(k: String) = row.getAsJsonArray(k).map { it.asString }
        ModelInfo(id = row["id"].asString, inputs = names("inputs").toSet(), parameters = names("parameters").toSet(),
            tariff = Tariff("USD", "snapshot") { _, _ -> rates }, effortLevels = names("efforts").map(Effort::valueOf),
            contextLength = row["context"].asInt, maxCompletionTokens = row["outputLimit"].asInt)
    }
    val initial = Profile(Backend.OPENROUTER, catalog["base"].asString, models.first().id)
    val base = Config(chat = initial, configured = true, dataConsent = true)
    val decisions = JsonParser.parseString(File(args[1]).readText()).asJsonArray.map { value ->
        val item = value.asJsonObject
        val edit = item["edit"].asBoolean
        val c = base.withModel(AUTO_MODEL, edit)
        val e = c.forMode(edit)
        val history = item.getAsJsonArray("history").map {
            val h = it.asJsonObject
            Exchange(h["prompt"].asString, h["answer"].asString, e.base, e.model, emptyList(), edit, true)
        }
        val current = if (item["focused"].asBoolean) LightVirtualFile() else null
        val attached = List(item["extra"].asInt) { Attachment(LightVirtualFile()) }
        val input = RouteInput.from(edit, item["prompt"].asString, history, attached, current)
        val route = c.decide(input, models, RoutePolicy.ADAPTIVE, RouteEvidence.bundled)
        val fixed = base.decide(input, models, RoutePolicy.ADAPTIVE, RouteEvidence.bundled)
        fun initialLimit(d: RouteDecision) =
            Messages(history, d.endpoint, edit, d.first.window, model = d.first.model) { true }.output
        mapOf("fixedLimit" to initialLimit(fixed), "autoLimit" to initialLimit(route), "window" to route.first.window,
            "model" to route.endpoint.model, "effort" to route.endpoint.effort.name.lowercase(),
            "risk" to route.risk, "category" to route.kind, "upgrades" to route.upgrades.size)
    }
    println(Gson().toJson(decisions))
}
