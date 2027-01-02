package dev.luke.assistant

import java.math.BigDecimal

/** Prices per million tokens, in the same currency. Write rates are full token prices. */
data class TokenRates(val input: BigDecimal, val output: BigDecimal, val cachedInput: BigDecimal? = null,
                      val cacheWrite: BigDecimal? = null, val cacheWrite12h: BigDecimal? = null) {
    init {
        require(listOfNotNull(input, output, cachedInput, cacheWrite, cacheWrite12h).all { it.signum() >= 0 })
        require(cacheWrite12h == null || cacheWrite != null)
    }

    fun estimate(usage: Usage): BigDecimal? {
        if (usage.input < 0 || usage.output < 0) return null
        val readPrice = cachedInput ?: input
        val reads = usage.cachedInput ?: if (usage.input == 0 || readPrice.compareTo(input) == 0) 0 else return null
        val writes = usage.cacheWrite ?: if (usage.input == 0 || cacheWrite == null) 0 else return null
        if (reads !in 0..usage.input || writes !in 0..(usage.input - reads)) return null
        // This client requests the default lifetime. When a split is supplied it must reconcile exactly.
        val extended = usage.cacheWrite12h ?: 0
        if (usage.cacheWrite30m != null || usage.cacheWrite12h != null) {
            if (usage.cacheWrite == null || usage.cacheWrite12h == null || extended !in 0..writes ||
                usage.cacheWrite30m != writes - extended) return null
        }
        val ordinary = usage.input - reads - writes
        var cost = input * ordinary.toBigDecimal() + readPrice * reads.toBigDecimal() + output * usage.output.toBigDecimal()
        if (writes > extended) cost += (cacheWrite ?: return null) * (writes - extended).toBigDecimal()
        if (extended > 0) cost += (cacheWrite12h ?: return null) * extended.toBigDecimal()
        return cost.movePointLeft(6)
    }

    fun cacheSavings(usage: Usage): BigDecimal? {
        if (usage.cachedInput == null || cachedInput == null && cacheWrite == null) return null
        val normal = input * usage.input.toBigDecimal() + output * usage.output.toBigDecimal()
        return normal.movePointLeft(6) - (estimate(usage) ?: return null)
    }

    fun reserve(inputTokens: Int, outputTokens: Int): BigDecimal {
        val highest = maxOf(input, cachedInput ?: input, cacheWrite ?: input, cacheWrite12h ?: input)
        return (highest * inputTokens.toBigDecimal() + output * outputTokens.toBigDecimal()).movePointLeft(6)
    }
}
