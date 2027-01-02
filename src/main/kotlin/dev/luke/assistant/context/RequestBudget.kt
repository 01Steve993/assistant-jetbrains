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
        // Include framing and reserve the highest applicable input rate, including cache writes.
        val input = 64 + turns.sumOf { it.content.toByteArray().size + 32 }
        val quote = tariff?.rates(input, System.currentTimeMillis())?.reserve(input, outputLimit)
        if (quote == null || tariff.currency != currency) stopped = "price_unknown"
        else if (spent + reserved + quote > limit) stopped = "budget_limit"
        else {
            reserved += quote
            return quote
        }
        return null
    }

    @Synchronized
    fun release(quote: BigDecimal) {
        reserved -= quote
        check(reserved.signum() >= 0)
    }

    @Synchronized
    fun record(quote: BigDecimal, charge: Charge?) {
        release(quote)
        if (charge == null || charge.currency != currency) {
            stopped = "cost_unknown"
            return
        }
        spent += charge.amount
        if (spent >= limit && stopped == null) stopped = "budget_limit"
    }
}
