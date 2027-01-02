package sandbox

import com.intellij.openapi.components.service
import dev.luke.assistant.*
import java.time.LocalDate

internal fun predictionSettings(config: Config): Config {
    val chat = config.forMode(false)
    val price = checkNotNull(config.priceFor(chat)).copy(write = "1.4", write12h = "2.8")
    return config.copy(nextEdits = false).withPrice(chat, price)
}

internal fun checkPrediction(existing: Boolean): String {
    val saved = settings()
    val chat = checkNotNull(saved.priceFor(saved.forMode(false)))
    if (existing) {
        check(!saved.nextEdits && chat.write == "1.4" && chat.write12h == "2.8")
    } else {
        check(saved.nextEdits && chat.write.isEmpty() && chat.write12h.isEmpty())
    }
    val day = LocalDate.of(2027, 1, 1)
    val capped = PredictionDay(day.toString(), 20, 2, mapOf("USD" to "0.03", "CNY" to "0.12"))
    val usage = service<PredictionUsage>()
    if (!existing) {
        check(usage.state == PredictionDay())
        usage.loadState(capped.copy(sent = 19))
        check(usage.claim(day))
    }
    check(usage.state == capped && !usage.claim(day))
    val tomorrow = PredictionUsage().also { it.loadState(usage.state) }
    check(tomorrow.claim(day.plusDays(1)) && tomorrow.state == PredictionDay(day.plusDays(1).toString(), 1))
    return if (existing) "Restored disabled prediction, cache write prices and 20/20 with USD and CNY costs."
    else "Prediction quota set at 20/20 with USD and CNY costs."
}
