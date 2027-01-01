package dev.luke.assistant

import com.google.gson.JsonObject
import com.google.gson.JsonParser

internal data class RatedTarget(val target: RouteTarget, val score: RoutingScore, val cost: Double?)

internal data class RoutingScore(val effort: Effort, val passed: Int, val stable: Int?, val trials: Int,
                                 val successes: Int, val latencyMs: Long, val issues: Map<RoundIssue, Int>,
                                 val usages: List<Usage>) {
    // Replay each round at today's tariff so tiered prices and cache discounts stay meaningful.
    fun cost(target: RouteTarget, now: Long): Double? {
        if (successes == 0 || usages.isEmpty()) return null
        val tariff = target.model?.tariff ?: officialTariff(target.endpoint)
        if (target.rates == null && tariff?.currency != target.endpoint.currency) return null
        var amount = java.math.BigDecimal.ZERO
        for (u in usages) {
            val rates = target.rates ?: tariff?.rates?.invoke(u.input, now) ?: return null
            amount += rates.estimate(u) ?: return null
        }
        return amount.toDouble() / successes
    }
}

/** Immutable, development-only measurements. A serving alias on another API is a different model. */
class RouteEvidence private constructor(private val rows: Map<Key, List<RoutingScore>>) {
    private data class Key(val backend: Backend, val base: String, val id: String, val kind: String)
    internal fun scores(e: Endpoint, info: ModelInfo, kind: String) =
        rows[Key(e.backend, e.base, info.id, kind)].orEmpty().filter {
            it.effort in e.chatEfforts(info)
        }

    // Only compare breadth for a complete, repeated matrix at the exact same effort.
    internal fun stableTasks(endpoint: Endpoint): Int? {
        var total = 0
        for (kind in kinds) {
            val scores = rows[Key(endpoint.backend, endpoint.base, endpoint.model, kind)] ?: return null
            total += scores.singleOrNull { it.effort == endpoint.effort }?.stable ?: return null
        }
        return total
    }

    companion object {
        private val kinds = setOf("qa", "retrieval", "fix", "refactor", "style", "recovery")
        val bundled by lazy {
            val resource = requireNotNull(RouteEvidence::class.java.getResourceAsStream("/routing-v1.json"))
            resource.bufferedReader().use { parse(it.readText()) }
        }

        fun parse(text: String): RouteEvidence {
            require(text.length <= 4_000_000)
            val root = JsonParser.parseString(text).asJsonObject
            fun JsonObject.str(field: String) = getAsJsonPrimitive(field).also { require(it.isString) }.asString
            fun JsonObject.int(field: String, range: IntRange) =
                getAsJsonPrimitive(field).also { require(it.isNumber) }.asString.toInt().also { require(it in range) }
            root.int("version", 1..1)
            require(root.str("split") == "dev" && root.str("suite").isNotBlank())
            val rows = mutableMapOf<Key, MutableList<RoutingScore>>()
            for (entry in root.getAsJsonArray("profiles")) {
                val obj = entry.asJsonObject
                val backend = Backend.valueOf(obj.str("backend").uppercase())
                val kind = obj.str("kind")
                require(kind in kinds)
                val key = Key(backend, obj.str("base"), obj.str("model"), kind)
                require(key.base.isNotBlank() && key.id.isNotBlank() && key.id != AUTO_MODEL)
                val effort = Effort.valueOf(obj.str("effort").uppercase())
                val n = obj.int("count", 12..12)
                val trials = obj.int("trials", 1..3).also { require(it != 2) }
                val passed = obj.int("passed", 0..n)
                val stable = if (trials >= 3) obj.int("stable", 0..passed) else null
                val successes = obj.int("successes", 0..n * trials)
                if (stable == null) require(successes == passed)
                else require(successes in (2 * passed + stable)..(n + passed + stable))
                val counts = obj.getAsJsonObject("issues")
                val issues = counts.keySet().associate {
                    RoundIssue.valueOf(it) to counts.int(it, 0..n * trials)
                }
                val usages = obj.getAsJsonArray("usages").map { item ->
                    val u = item.asJsonObject
                    val input = u.int("input", 0..Int.MAX_VALUE)
                    Usage(input, u.int("output", 0..Int.MAX_VALUE), if (u.has("cachedInput")) u.int("cachedInput", 0..input) else null)
                }
                require(usages.isEmpty() || usages.size in n * trials..n * trials * 6)
                val group = rows.getOrPut(key) { mutableListOf() }
                require(group.none { it.effort == effort })
                group += RoutingScore(effort, passed, stable, trials, successes,
                    obj.int("latencyMs", 0..Int.MAX_VALUE).toLong(), issues, usages)
            }
            return RouteEvidence(rows)
        }
    }
}
