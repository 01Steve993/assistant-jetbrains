package dev.luke.assistant

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset

data class Charge(val amount: BigDecimal, val currency: String, val source: String)

// Monetary amounts use the provider's currency. All TokenRates are per million tokens.
class Tariff(val currency: String, val source: String, val rates: (input: Int, timestamp: Long) -> TokenRates?) {
    fun estimate(usage: Usage, timestamp: Long): Charge? =
        rates(usage.input, timestamp)?.estimate(usage)?.let { Charge(it, currency, source) }
}

private val decimal = Regex("""(?:0|[1-9]\d{0,11})(?:\.\d{1,24})?(?:[eE][+-]?\d{1,2})?""")

internal fun JsonElement?.amount(): BigDecimal? {
    if (this == null || !isJsonPrimitive) return null
    val text = asString
    return if (decimal.matches(text)) text.toBigDecimalOrNull() else null
}

private fun JsonObject.field(key: String) = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
private fun JsonElement?.obj() = this?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonElement?.array() = this?.takeIf { it.isJsonArray }?.asJsonArray

// Only text inference. Non-token charges and unfamiliar conditions require a reported cost.
fun openRouterTariff(value: JsonElement?): Tariff? {
    val price = value.obj() ?: return null
    if (listOf("request", "internal_reasoning").any { price.has(it) && price[it].amount()?.signum() != 0 }) return null
    fun rates(p: JsonObject): TokenRates? {
        fun rate(k: String) = (p[k] ?: price[k]).amount()?.movePointRight(6)
        for (k in listOf("input_cache_read", "input_cache_write", "input_cache_write_1h")) {
            if ((p.has(k) || price.has(k)) && rate(k) == null) return null
        }
        // The client does not request Anthropic's optional 1h TTL. Never reuse that price for a 12h write.
        return TokenRates(rate("prompt") ?: return null, rate("completion") ?: return null,
            rate("input_cache_read"), rate("input_cache_write"))
    }
    val base = rates(price) ?: return null
    val steps = sortedMapOf(0 to base)
    val windows = mutableListOf<Pair<IntRange, TokenRates>>()
    val fields = setOf("prompt", "completion", "input_cache_read", "input_cache_write", "input_cache_write_1h",
        "audio", "input_audio_cache", "min_prompt_tokens", "utc_start", "utc_end")
    if (price.has("overrides")) for (element in price["overrides"].array() ?: return null) {
        val entry = element.obj() ?: return null
        if (!fields.containsAll(entry.keySet())) return null
        val tier = rates(entry) ?: return null
        fun int(k: String) = entry.get(k)?.toString()?.toIntOrNull()
        if (entry.has("utc_start") || entry.has("utc_end")) {
            fun minute(k: String): Int? {
                val t = int(k) ?: return null
                if (t !in 0..2400 || t % 100 >= 60) return null
                return t / 100 * 60 + t % 100
            }
            if (entry.has("min_prompt_tokens") || steps.size > 1) return null
            val from = minute("utc_start") ?: return null
            val to = minute("utc_end") ?: return null
            if (from == to) return null
            if (from < to) windows += (from until to) to tier
            else {
                windows += (from until 1440) to tier
                windows += (0 until to) to tier
            }
        } else {
            val threshold = int("min_prompt_tokens")?.takeIf { it in 1 until Int.MAX_VALUE } ?: return null
            // min_prompt_tokens is exclusive. The threshold itself is still billed at the previous rate.
            if (windows.isNotEmpty() || steps.put(threshold + 1, tier) != null) return null
        }
    }
    return Tariff("USD", "catalog") { input, ms ->
        if (windows.isEmpty()) steps.entries.last { it.key <= input }.value
        else {
            val minute = ((ms / 60000) % 1440).toInt()
            windows.lastOrNull { minute in it.first }?.second ?: base
        }
    }
}

private fun inputRange(raw: String): IntRange? {
    val s = raw.lowercase().replace(" ", "").replace("≤", "<=")
    if (s == "default") return 0..Int.MAX_VALUE
    val match = Regex("""(?:(\d+)(k|m)?(<=?))?input(?:(<=?)(\d+)(k|m)?)?""").matchEntire(s) ?: return null
    val g = match.groupValues
    fun count(i: Int): Int? {
        val n = g[i].toIntOrNull() ?: return null
        val factor = when (g[i+1]) { "k" -> 1_000L; "m" -> 1_000_000L; else -> 1L }
        return (n * factor).takeIf { it < Int.MAX_VALUE }?.toInt()
    }
    if (g[1].isEmpty() && g[5].isEmpty()) return null
    val low = if (g[1].isEmpty()) 0 else (count(1) ?: return null) + if (g[3] == "<") 1 else 0
    val high = if (g[5].isEmpty()) Int.MAX_VALUE else (count(5) ?: return null) - if (g[4] == "<") 1 else 0
    return (low..high).takeUnless { it.isEmpty() }
}

fun bailianTariff(value: JsonElement?): Tariff? {
    val tiers = mutableListOf<Pair<IntRange, Map<String, TokenRates>>>()
    for (group in value.array() ?: return null) {
        val part = group.obj() ?: return null
        val range = inputRange(part.field("range_name") ?: return null) ?: return null
        val bands = mutableMapOf<String, MutableMap<String, BigDecimal>>()
        for (element in part["prices"].array() ?: return null) {
            val item = element.obj() ?: return null
            val kind = when (item.field("type")) {
                "input_token" -> "input"
                "output_token" -> "output"
                "cached_input_token", "cache_read_input_token" -> "cache"
                else -> return null
            }
            val unit = item.field("price_unit")?.lowercase()?.replace(" ", "")
            if (unit !in setOf("每百万tokens", "每百万token", "元/百万tokens", "元/百万token")) return null
            val band = if (item.has("time_band")) item.field("time_band") ?: return null else "standard"
            val rates = bands.getOrPut(band) { mutableMapOf() }
            if (rates.put(kind, item["price"].amount() ?: return null) != null) return null
        }
        if (bands.keys != setOf("standard") && bands.keys != setOf("peak", "off_peak")) return null
        tiers += range to bands.mapValues { (_, rates) ->
            TokenRates(rates["input"] ?: return null, rates["output"] ?: return null, rates["cache"])
        }
    }
    if (tiers.isEmpty()) return null
    return Tariff("CNY", "catalog") { n, ms ->
        val bands = tiers.singleOrNull { n in it.first }?.second
        bands?.get("standard") ?: when (peak(ms)) {
            true -> bands?.get("peak")
            false -> bands?.get("off_peak")
            null -> null
        }
    }
}

private fun peak(ms: Long): Boolean? {
    val time = Instant.ofEpochMilli(ms).atOffset(ZoneOffset.ofHours(8))
    if (time.dayOfWeek.value > 5 || time.hour !in 9..11 && time.hour !in 14..17) return false
    val day = time.monthValue * 100 + time.dayOfMonth
    val holidays = when (time.year) {
        2026 -> listOf(101..103, 215..223, 404..406, 501..505, 619..621, 925..927, 1001..1007)
        2027 -> listOf(101..103, 205..213, 403..405, 501..505, 609..609, 915..915, 1001..1007)
        else -> return null
    }
    return holidays.none { day in it }
}

// Official text rates. Never map a third-party endpoint by model name alone.
fun officialTariff(e: Endpoint): Tariff? {
    fun rates(input: String, output: String, cached: String?) =
        TokenRates(input.toBigDecimal(), output.toBigDecimal(), cached?.toBigDecimal())
    if (e.backend == Backend.DEEPSEEK) {
        val flash = when (e.model) {
            "deepseek-flash" -> true
            "deepseek-v4-pro" -> false
            else -> return null
        }
        return Tariff("USD", "reference") { _, ms ->
            when (peak(ms)) {
                true -> if (flash) rates("0.30", "1.20", "0.006") else rates("1.32", "3.96", "0.044")
                false -> if (flash) rates("0.15", "0.60", "0.003") else rates("0.66", "1.98", "0.022")
                null -> null
            }
        }
    }
    if (!e.officialOpenAI) return null
    val family = e.model.replace(Regex("""-\d{4}-\d{2}-\d{2}$"""), "")
    val standard = when (family) {
        "gpt-6.3-astra", "gpt-6.2-astra" -> rates("8", "40", "0.40")
        "gpt-6.2-sol", "gpt-6.1-sol" -> rates("2", "10", "0.10")
        "gpt-6.1-terra" -> rates("1", "5", "0.05")
        "gpt-6-luna" -> rates("0.10", "0.50", "0.01")
        "gpt-6-astra" -> rates("10", "50", "1")
        "gpt-6-sol" -> rates("2", "10", "0.20")
        "gpt-5.6", "gpt-5.6-sol", "gpt-5.5" -> rates("5", "30", "0.50")
        "gpt-5.6-terra" -> rates("2", "12", "0.20")
        "gpt-5.6-luna" -> rates("0.20", "1.20", "0.02")
        "gpt-5.2-pro" -> rates("21", "168", null)
        "gpt-5.3-codex" -> rates("1.75", "14", "0.175")
        "gpt-5.4-pro", "gpt-5.5-pro" -> rates("30", "180", null)
        "gpt-5.4" -> rates("2.50", "15", "0.25")
        "gpt-5.4-mini" -> rates("0.75", "4.50", "0.075")
        "gpt-5.4-nano" -> rates("0.20", "1.25", "0.02")
        else -> return null
    }
    val writes = family.startsWith("gpt-6") || family.startsWith("gpt-5.6")
    val short = if (writes) standard.copy(cacheWrite = standard.input * "1.25".toBigDecimal(),
        cacheWrite12h = standard.input * "2.5".toBigDecimal()) else standard
    // Standard long-context prices apply to the entire request, including output and cached input.
    val long = if (writes || family in setOf("gpt-5.4", "gpt-5.4-pro", "gpt-5.5", "gpt-5.5-pro")) {
        val twice = 2.toBigDecimal()
        TokenRates(short.input * twice, short.output * "1.5".toBigDecimal(), short.cachedInput?.times(twice),
            short.cacheWrite?.times(twice), short.cacheWrite12h?.times(twice))
    } else null
    return Tariff("USD", "reference") { input, _ -> if (input <= 272000) short else long }
}
