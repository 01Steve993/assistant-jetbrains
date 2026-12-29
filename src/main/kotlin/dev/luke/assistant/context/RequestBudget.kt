package dev.luke.assistant

import java.math.BigDecimal

/** One sequential evaluation batch. Local estimates cannot enforce an account-level spending cap. */
class RequestBudget(val limit: BigDecimal, val currency: String) {
    init { require(limit.signum() > 0 && currency in setOf("CNY", "USD")) }
    var spent = BigDecimal.ZERO
        private set
    var stopped: String? = null
        private set

    fun admit(turns: List<Turn>, outputLimit: Int, tariff: Tariff?): Boolean {
        if (stopped != null) return false
        // Allow room for chat framing, assume no cache hits and the full output allowance.
        val input = 64 + turns.sumOf { it.content.toByteArray().size + 32 }
        val quote = tariff?.estimate(Usage(input, outputLimit, 0), System.currentTimeMillis())
        if (quote == null || quote.currency != currency) stopped = "price_unknown"
        else if (spent + quote.amount > limit) stopped = "budget_limit"
        return stopped == null
    }

    fun record(charge: Charge?) {
        if (charge == null || charge.currency != currency) {
            stopped = "cost_unknown"
            return
        }
        spent += charge.amount
        if (spent >= limit) stopped = "budget_limit"
    }
}
