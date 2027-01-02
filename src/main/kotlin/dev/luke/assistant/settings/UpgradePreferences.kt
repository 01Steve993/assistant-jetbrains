package dev.luke.assistant

import com.intellij.openapi.components.*

// CodeTwill 1.0 rewrites Assistant.xml without unknown fields on downgrade.
// Keep only settings that would otherwise silently change the cost of a later upgrade.
data class ExtraPreferences(var nextEdits: Boolean = true, var prices: Map<String, PriceFields> = emptyMap())

@Service(Service.Level.APP)
@State(name = "CodeTwillPreferences", storages = [Storage("CodeTwillPreferences.xml", roamingType = RoamingType.DISABLED)])
class UpgradePreferences : PersistentStateComponent<ExtraPreferences> {
    @Volatile private var data = ExtraPreferences()
    override fun getState() = data
    override fun loadState(state: ExtraPreferences) { data = state }

    internal fun remember(config: Config) {
        data = ExtraPreferences(config.nextEdits, config.prices.filterValues { it.write.isNotEmpty() && it.rates() != null })
    }

    internal fun restore(config: Config): Config {
        val previous = data
        if (!config.configured) return config
        val prices = config.prices.mapValues { (id, fields) ->
            val saved = previous.prices[id]
            if (saved != null && saved.copy(write = "", write12h = "") == fields && saved.rates() != null) saved
            else fields
        }
        return config.copy(nextEdits = config.nextEdits && previous.nextEdits, prices = prices)
    }
}
