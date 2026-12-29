package dev.luke.assistant

import java.math.BigDecimal

/** Prices per million tokens, in the same currency. */
data class TokenRates(val input: BigDecimal, val output: BigDecimal, val cachedInput: BigDecimal? = null) {
    init {
        require(input.signum() >= 0 && output.signum() >= 0 && (cachedInput == null || cachedInput.signum() >= 0))
    }

    fun estimate(usage: Usage): BigDecimal? {
        var cost = input * usage.input.toBigDecimal() + output * usage.output.toBigDecimal()
        if (cachedInput != null && cachedInput.compareTo(input) != 0 && usage.input > 0) {
            val hits = usage.cachedInput ?: return null
            cost += (cachedInput - input) * hits.toBigDecimal()
        }
        return cost.movePointLeft(6)
    }
}
