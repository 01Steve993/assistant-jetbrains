package dev.luke.assistant

import java.math.BigDecimal

/** Each concurrent request reserves its own quote until the provider responds. Local estimates cannot enforce an account-level spending cap. */
class RequestBudget(val limit: BigDecimal, val currency: String) {
    init { require(limit.signum() > 0 && currency in setOf("CNY", "USD")) }
    private var reserved = BigDecimal.ZERO
    @Volatile var spent = BigDecimal.ZERO
        private set
    @Volatile var stopped: String? = null
        private set

    @Synchronized
    fun reserve(turns: List<Turn>, outputLimit: Int, tariff: Tariff?): BigDecimal? {
        if (stopped != null) return null
        // Allow room for chat framing, assume no cache hits and the full output allowance.
        val input = 64 + turns.sumOf { it.content.toByteArray().size + 32 }
        val quote = tariff?.estimate(Usage(input, outputLimit, 0), System.currentTimeMillis())
        if (quote == null || quote.currency != currency) stopped = "price_unknown"
        else if (spent + reserved + quote.amount > limit) stopped = "budget_limit"
        else {
            reserved += quote.amount
            return quote.amount
        }
        return null
    }

    @Synchronized
    fun record(quote: BigDecimal, charge: Charge?) {
        reserved -= quote
        check(reserved.signum() >= 0)
        if (charge == null || charge.currency != currency) {
            stopped = "cost_unknown"
            return
        }
        spent += charge.amount
        if (spent >= limit && stopped == null) stopped = "budget_limit"
    }
}
