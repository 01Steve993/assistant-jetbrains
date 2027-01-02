package dev.luke.assistant

import com.intellij.openapi.components.*
import java.math.BigDecimal
import java.time.LocalDate

data class PredictionDay(var date: String = "", var sent: Int = 0, var known: Int = 0,
                         var totals: Map<String, String> = emptyMap())

/** One counter for all projects using this IDE profile. No prompts, paths or account IDs. */
@Service(Service.Level.APP)
@State(name = "CodeTwillPredictionUsage", storages = [Storage("CodeTwillPredictionUsage.xml", roamingType = RoamingType.DISABLED)])
class PredictionUsage : PersistentStateComponent<PredictionDay> {
    private var current = PredictionDay()
    @Synchronized override fun getState() = current.copy()
    @Synchronized override fun loadState(state: PredictionDay) {
        current = state.copy(sent = state.sent.coerceIn(0, LIMIT), known = state.known.coerceIn(0, state.sent.coerceIn(0, LIMIT)),
            totals = state.totals.filter { (k, v) -> k in setOf("CNY", "USD") &&
                v.length <= 64 && v.matches(Regex("""[0-9]+(\.[0-9]+)?""")) })
    }

    @Synchronized fun claim(day: LocalDate): Boolean {
        if (current.date != day.toString()) current = PredictionDay(day.toString())
        if (current.sent >= LIMIT) return false
        current.sent++
        return true
    }

    @Synchronized fun releaseUnsent(day: LocalDate) {
        if (day.toString() != current.date) return
        check(current.sent > current.known)
        current.sent--
    }

    @Synchronized fun record(day: LocalDate, charge: Charge?) {
        if (day.toString() != current.date || charge == null || current.known >= current.sent) return
        val old = current.totals[charge.currency]?.toBigDecimal() ?: BigDecimal.ZERO
        current.totals = current.totals + (charge.currency to (old + charge.amount).stripTrailingZeros().toPlainString())
        current.known++
    }

    @Synchronized fun summary(day: LocalDate = LocalDate.now()): String {
        val usage = current.takeIf { it.date == day.toString() } ?: PredictionDay()
        return buildString {
            append("今日下一处预测 ${usage.sent}/$LIMIT 次额外请求")
            for ((currency, total) in usage.totals) append(" · $currency $total")
            if (usage.known < usage.sent) append(" · ${usage.sent - usage.known} 次费用未知")
        }
    }

    companion object { const val LIMIT = 20 }
}
