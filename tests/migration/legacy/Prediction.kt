package sandbox

import dev.luke.assistant.Config

internal fun predictionSettings(config: Config) = config
internal fun checkPrediction(existing: Boolean) = if (existing) "Rollback with a previous prediction counter." else "Legacy profile."
