package dev.luke.assistant

const val AUTO_MODEL = "@codetwill/auto"

private val complexTask = Regex(
    """跨(文件|模块|项目)|多(文件|模块)|重构|迁移|重命名|调用(链|方|点|位置)|所有引用|哪些文件|架构|并发|单元测试|排查|根因|逐行|\b(refactor|migrate|rename|architecture|debug|multi[- ]file|unit tests?|call sites?|callers|references)\b""",
    RegexOption.IGNORE_CASE
)
private val lightweight = Regex("""(?i)\b(flash|mini|nano|lite|small|fast)\b""")
private val coding = Regex("""(?i)\b(code|coder|coding|codex)\b""")

/** One local decision per user request. A single model handles every subsequent tool round. */
fun Config.route(edit: Boolean, prompt: String, files: Int, images: Boolean, available: List<ModelInfo>): Endpoint {
    val normal = forMode(edit)
    if (normal.model != AUTO_MODEL) return normal
    val units = Context.units(prompt)
    val complex = files > 1 || units >= 600 || complexTask.containsMatchIn(prompt)
    val short = !complex && !edit && units <= 160
    val candidates = available.filter {
        it.specialty == null && (!normal.officialOpenAI || it.chatFill) && (!images || it.acceptsImages == true) &&
            (it.contextLength == null || it.contextLength >= maxOf(Context.windowLimits.first, units + 1024))
    }
    if (candidates.isEmpty()) throw ServiceProblem(if (images) "当前可用模型中没有声明支持图片的模型。"
        else "没有可自动选择的模型，请刷新列表或检查模型权限。")

    fun levels(model: ModelInfo) = model.effortLevels.ifEmpty { normal.copy(model = model.id).efforts }
    val now = System.currentTimeMillis()
    val chosen = candidates.minWith(
        compareByDescending<ModelInfo> { model ->
            when {
                complex -> (if (Effort.HIGH in levels(model)) 4 else 0) +
                    (if (Effort.MAX in levels(model)) 2 else 0) +
                    (if (model.parameters?.contains("structured_outputs") == true) 1 else 0)
                edit -> if (model.parameters?.contains("structured_outputs") == true) 2 else if (coding.containsMatchIn(model.id)) 1 else 0
                else -> 0
            }
        }.thenBy { complex && it.effortLevels.isEmpty() && lightweight.containsMatchIn(it.id) }.thenBy { model ->
            val endpoint = normal.copy(model = model.id)
            val rates = priceFor(endpoint)?.rates() ?: (model.tariff ?: officialTariff(endpoint))?.rates(1024, now)
            rates?.let { (it.input * 4.toBigDecimal() + it.output).toDouble() } ?: Double.POSITIVE_INFINITY
        }.thenByDescending { short == lightweight.containsMatchIn(it.id) }
    )
    val preference = when {
        complex -> listOf(Effort.HIGH, Effort.MEDIUM)
        short -> listOf(Effort.NONE, Effort.MINIMAL, Effort.LOW)
        else -> listOf(Effort.MEDIUM, Effort.LOW)
    }
    val supported = levels(chosen)
    return normal.copy(model = chosen.id, effort = preference.firstOrNull { it in supported } ?: supported.first())
}
