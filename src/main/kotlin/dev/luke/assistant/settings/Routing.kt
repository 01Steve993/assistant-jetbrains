package dev.luke.assistant

import com.intellij.openapi.vfs.VirtualFile

const val AUTO_MODEL = "@codetwill/auto"

private val complexTask = Regex(
    """跨(文件|模块|项目)|多(文件|模块)|重构|迁移|重命名|调用(链|方|点|位置)|所有引用|哪些文件|架构|并发|单元测试|排查|根因|逐行|\b(refactor|migrate|rename|architecture|debug|multi[- ]file|unit tests?|call sites?|callers|references)\b""",
    RegexOption.IGNORE_CASE
)
private val lightweight = Regex("""(?i)\b(flash|mini|nano|lite|small|fast)\b""")
private val coding = Regex("""(?i)\b(code|coder|coding|codex)\b""")

/** 0.5.3 baseline. Only the fallback supplies an explicit complexity decision. */
fun Config.route(edit: Boolean, prompt: String, files: Int, images: Boolean, available: List<ModelInfo>,
                 complexity: Boolean? = null): Endpoint {
    val normal = forMode(edit)
    if (normal.model != AUTO_MODEL) return normal
    val units = Context.units(prompt)
    val complex = complexity ?: (files > 1 || units >= 600 || complexTask.containsMatchIn(prompt))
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

enum class RoutePolicy { LEGACY, RISK, ADAPTIVE }
enum class Risk(val label: String) { LOW("低风险"), MEDIUM("中风险"), HIGH("高风险") }

data class RouteInput(val edit: Boolean, val prompt: String, val files: Int = 0, val images: Int = 0,
                      val attachmentUnits: Int = 0, val historyUnits: Int = 0, val sensitiveFollowUp: Boolean = false) {
    companion object {
        // Only user-visible data belongs here. Never pass a benchmark's expected edits or labels.
        fun from(edit: Boolean, prompt: String, history: List<Exchange>, attachments: List<Attachment>,
                 current: VirtualFile?, uploads: List<PastedFile> = emptyList()): RouteInput {
            val files = (attachments.map { it.file } + listOfNotNull(current)).distinct().size
            val text = uploads.mapNotNull { it.text }
            val reserve = minOf(8000, files * 900 + text.sumOf { minOf(Context.units(it), 2400) })
            val recent = history.takeLast(2).sumOf { Context.units(it.prompt) + Context.units(it.answer) }
            val previous = history.lastOrNull()?.takeIf { it.edit && it.complete }?.prompt
            val sensitiveFollowUp = edit && previous != null && recover.containsMatchIn(prompt) &&
                (sensitive.containsMatchIn(previous) || restructuring(previous) || fragileEdit(previous))
            return RouteInput(edit, prompt, files + text.size, uploads.count { it.png != null },
                reserve, minOf(2048, recent), sensitiveFollowUp)
        }
    }
}

private val sensitive = Regex("""(?i)登录|鉴权|认证|授权|权限|支付|金额|扣款|库存|退款|回滚|原子性|幂等|溢出|饱和|回绕|绕回|并发|事务|锁|异步|删除|密钥|数据迁移|安全|overflow|underflow|rollback|atomicity|inventory|refund|idempoten|authentication|authori[zs]|auth\b|login|permission|payment|billing|concurren|transaction|async|delet|credential|security""")
private val restructure = Regex("""(?i)跨模块|跨文件|多文件|多个模块|各模块|重构|重命名|更名为|迁移|同步所有|移动文件|(?:拆分|抽取|提取|移)[^\n]{0,16}(?:文件|模块)|extract .{0,32}(?:file|module)|refactor|rename|migrat|multi[- ](file|module)|across (all |the )?(files|modules)""")
private val locate = Regex("""(?i)调用方|调用者|调用行|调用点|所有(?:实际)?调用|所有引用|调用链|引用位置|定位|所有使用|哪些文件|定义和|定义与|find (all|usage)|call(er| site)|invocations|references|usages""")
private val relocated = Regex("""(?i)(?:文件|目录|模块|包)(?:移到|移至|挪到|搬到|迁至)|(?:移除|删除|删掉|移动|挪到|移到|移至|搬到)[^\n]{0,32}(?:文件|目录|模块|[\w.-]+/|\w+\.\w{1,8}\b)|\b(?:move|remove|delete)\b[^\n]{0,40}\b(?:file|folder|directory|module|package)s?\b""")
private fun restructuring(text: String) = restructure.containsMatchIn(text) || relocated.containsMatchIn(text)
private val indirect = Regex("""(?i)委托|间接调用|动态分派|多态|重载|反射|递归[^\n]{0,16}影响|delegate|indirect call|overload|dynamic dispatch|recurs\w{0,5} [^\n]{0,16}impact""")
private val clarify = Regex("""(?i)向我确认|先问我|请先澄清|只(?:需|用)[^\n]{0,12}(?:提问|确认)|ask me (?:first|to clarify)|clarify before""")
private val fragileBoundary = Regex("""(?i)代理对|字素簇?|码点|表情[^\n]{0,10}截断|闰年|夏令时|跨时区|区间[^\n]{0,10}(?:合并|并集|重叠)|surrogate pair|grapheme|code point|leap year|daylight saving|overlapping intervals""")
private val deduplicate = Regex("""(?i)去重|消除重复|deduplicat|de-dup""")
private val transformKeys = Regex("""(?i)分组|归一化|大写|小写|group by|case[- ]insensitive|lowercase|uppercase|normaliz""")
private fun fragileEdit(text: String) = fragileBoundary.containsMatchIn(text) ||
    (deduplicate.containsMatchIn(text) && transformKeys.containsMatchIn(text))
private val subtleRead = Regex("""(?i)闭包|共享[^\n]{0,10}(?:内存|引用)|(?:数组|视图)[^\n]{0,8}共享|(?:走|进入|命中)[^\n]{0,10}分支|closure|shared (?:memory|reference)""")
private val recover = Regex("""(?i)上次|上一条|刚才|继续修|纠正|仍然|还是有问题|依然报错|之前提到|still (fails|broken)|previous (attempt|answer)|try again|as discussed""")
private val conventions = Regex("""(?i)同包|惯例|风格|补测试|新增测试|单元测试|package style|conventions?|unit tests?""")
private val describe = Regex("""(?i)解释|说明|讲解|总结|什么|含义|注释|文档|翻译|explain|summari[sz]e|comments?|docstring""")

data class RouteTarget(val endpoint: Endpoint, val model: ModelInfo?, val window: Int, val rates: TokenRates?)
data class RouteDecision(val first: RouteTarget, val kind: String, val risk: Risk, val reason: String?,
                         val upgrades: Map<RoundIssue, RouteTarget> = emptyMap(),
                         val excluded: Map<String, Int> = emptyMap()) {
    val endpoint get() = first.endpoint
}

/** The sidebar and the sandbox call this function once, before constructing AssistantTask. */
fun Config.decide(input: RouteInput, available: List<ModelInfo>, policy: RoutePolicy = RoutePolicy.ADAPTIVE,
                  evidence: RouteEvidence? = null): RouteDecision {
    val selected = forMode(input.edit)
    val prompt = input.prompt
    val retrieval = !input.edit && locate.containsMatchIn(prompt)
    val indirectLookup = retrieval && indirect.containsMatchIn(prompt)
    val clarification = !input.edit && !indirectLookup && clarify.containsMatchIn(prompt)
    val refactor = input.edit && restructuring(prompt)
    val kind = when {
        clarification || recover.containsMatchIn(prompt) -> "recovery"
        retrieval -> "retrieval"
        !input.edit -> "qa"
        refactor -> "refactor"
        conventions.containsMatchIn(prompt) -> "style"
        else -> "fix"
    }
    val risk = when {
        input.edit && (input.sensitiveFollowUp || sensitive.containsMatchIn(prompt) ||
            refactor || input.files > 1 || fragileEdit(prompt)) -> Risk.HIGH
        clarification -> Risk.LOW
        indirectLookup -> Risk.HIGH
        kind == "retrieval" || kind == "recovery" -> Risk.MEDIUM
        kind == "qa" && subtleRead.containsMatchIn(prompt) -> Risk.MEDIUM
        kind == "style" && deduplicate.containsMatchIn(prompt) -> Risk.MEDIUM
        kind == "style" && input.files == 1 && !complexTask.containsMatchIn(prompt) -> Risk.LOW
        describe.containsMatchIn(prompt) || (!input.edit && !complexTask.containsMatchIn(prompt) && input.files < 2) -> Risk.LOW
        else -> Risk.MEDIUM
    }
    fun target(e: Endpoint, info: ModelInfo? = null): RouteTarget {
        val autoLimit = contextWindows[selected.base + "|" + selected.model]
        val configured = contextWindows[e.base + "|" + e.model] ?: window(selected)
        val size = minOf(configured, autoLimit ?: configured)
        return RouteTarget(e, info, minOf(size, info?.contextLength ?: size), priceFor(e)?.rates())
    }
    if (selected.model != AUTO_MODEL) {
        val info = if (selected.backend == Backend.OPENROUTER) available.find { it.id == selected.model } else null
        if (selected.backend == Backend.OPENROUTER && selected.effort !in selected.chatEfforts(info))
            throw ServiceProblem("当前模型不再支持已选思考档位，请刷新目录并重新选择。")
        return RouteDecision(target(selected, info), kind, risk, null)
    }
    if (policy == RoutePolicy.LEGACY) {
        val old = route(input.edit, prompt, input.files, input.images > 0, available)
        return RouteDecision(RouteTarget(old, null, window(selected), priceFor(old)?.rates()), kind, risk, "原选模规则")
    }
    val units = Context.units(prompt)
    val minWindow = maxOf(Context.windowLimits.first, units + input.attachmentUnits + input.historyUnits +
        input.images * (if (selected.backend == Backend.DEEPSEEK) 1024 else 1600) + 3072)
    val excluded = mutableMapOf<String, Int>()
    val viable = available.filter { m ->
        val reason = when {
            m.id == AUTO_MODEL || m.specialty != null || (selected.officialOpenAI && !m.chatFill) ||
                m.inputs?.contains("text") == false -> "endpoint"
            input.images > 0 && m.acceptsImages != true -> "image"
            target(selected.copy(model = m.id), m).window < minWindow -> "context"
            else -> return@filter true
        }
        excluded[reason] = (excluded[reason] ?: 0) + 1
        false
    }.sortedBy { it.id }
    if (viable.isEmpty()) throw ServiceProblem(when {
        available.isEmpty() -> "当前目录没有候选模型，请刷新或检查模型权限。"
        input.images > 0 && available.none { it.acceptsImages == true } -> "当前可用模型中没有声明支持图片的模型。"
        else -> "没有符合任务类型和上下文容量要求的模型，请检查窗口大小或缩减附件。"
    })
    val now = System.currentTimeMillis()
    val stats = evidence ?: RouteEvidence.bundled
    val tested = viable.flatMap { info ->
        val e = selected.copy(model = info.id)
        stats.scores(e, info, kind).map { score ->
            val choice = target(e.copy(effort = score.effort), info)
            RatedTarget(choice, score, score.cost(choice, now))
        }
    }
    val intent = when (kind) {
        "retrieval" -> "定位引用"
        "refactor" -> "重构"
        "style" -> "同包实现"
        "recovery" -> "后续纠错"
        "fix" -> "逻辑修改"
        else -> "问答"
    }
    val prefix = "$intent · ${risk.label} · "
    fun fallback(): RouteDecision {
        val heavy = risk == Risk.HIGH || (risk == Risk.MEDIUM && (input.files > 1 || complexTask.containsMatchIn(prompt)))
        val chosen = route(input.edit, prompt, input.files, input.images > 0, viable, heavy)
        val basis = if (viable.size == 1) "仅一个候选" else "样本不足，按能力和价格"
        return RouteDecision(target(chosen, viable.first { it.id == chosen.model }), kind, risk, prefix + basis, excluded = excluded)
    }
    if (tested.map { it.target.endpoint.model }.distinct().size < 2 || tested.map { it.score.trials }.distinct().size != 1)
        return fallback()
    val best = tested.maxOf { it.score.passed }
    val pool = tested.filter { it.score.passed >= best - 1 && it.score.successes > 0 }
    if (best == 0 || pool.isEmpty()) return fallback()
    if (risk == Risk.HIGH && pool.size > 1 && pool.any { it.score.stable == null }) return fallback()
    val priced = pool.all { it.cost != null }
    if (risk == Risk.LOW && !priced) return fallback()
    val order = compareByDescending<RatedTarget> {
        when (risk) {
            Risk.LOW -> 0
            Risk.MEDIUM -> -it.score.issues.filterKeys { issue ->
                issue in setOf(RoundIssue.TOOL_ARGUMENTS, RoundIssue.UNKNOWN_TOOL, RoundIssue.TOOL_BATCH, RoundIssue.CITATION)
            }.values.sum()
            Risk.HIGH -> it.score.stable ?: it.score.passed
        }
    }.thenByDescending { if (risk == Risk.HIGH) it.score.passed else 0 }
        .thenBy { if (priced) it.cost else null }.thenBy { it.score.latencyMs }
        .thenBy { it.target.endpoint.model }.thenBy { it.score.effort }
    val winner = pool.minWith(order)
    val upgrades = mutableMapOf<RoundIssue, RouteTarget>()
    if (priced && risk == Risk.HIGH && policy == RoutePolicy.ADAPTIVE) {
        for ((issue, failures) in winner.score.issues) {
            if (issue !in upgradeIssues || failures < 2) continue
            val alternative = pool.filter { other ->
                other.target.endpoint.model != winner.target.endpoint.model && other.score.trials >= 3 &&
                    other.score.trials == winner.score.trials && other.cost != null &&
                    (other.score.issues[issue] ?: 0) <= failures - 2
            }.minWithOrNull(order)
            if (alternative != null) upgrades[issue] = alternative.target
        }
    }
    val basis = when (risk) {
        Risk.LOW -> "达标后优先成本"
        Risk.MEDIUM -> "优先校验和工具表现"
        Risk.HIGH -> "优先通过率和稳定性"
    }
    return RouteDecision(winner.target, kind, risk, prefix + basis, upgrades, excluded)
}

internal val upgradeIssues = setOf(RoundIssue.EDIT_FORMAT, RoundIssue.EDIT_ANCHOR, RoundIssue.JAVA_DIAGNOSTIC,
    RoundIssue.PYTHON_IMPORT, RoundIssue.TOOL_ARGUMENTS, RoundIssue.TOOL_BATCH)
