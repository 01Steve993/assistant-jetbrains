package dev.luke.assistant

import com.intellij.openapi.vfs.VirtualFile

const val AUTO_MODEL = "@codetwill/auto"

private val complexTask = Regex(
    """跨(文件|模块|项目)|多(文件|模块)|重构|迁移|重命名|调用(链|方|点|位置)|所有引用|哪些文件|架构|并发|单元测试|排查|根因|逐行|\b(refactor|migrate|rename|architecture|debug|multi[- ]file|unit tests?|call sites?|callers|references)\b""",
    RegexOption.IGNORE_CASE
)
private val lightweight = Regex("""(?i)\b(flash|mini|nano|lite|small|fast)\b""")
private val coding = Regex("""(?i)\b(code|coder|coding|codex)\b""")

/** Without a risk assessment use the 0.5.3 baseline. */
fun Config.route(edit: Boolean, prompt: String, files: Int, images: Boolean, available: List<ModelInfo>,
                 risk: Risk? = null): Endpoint {
    val normal = forMode(edit)
    if (normal.model != AUTO_MODEL) return normal
    val units = Context.units(prompt)
    val complex = when (risk) {
        Risk.HIGH -> true
        Risk.LOW -> false
        Risk.MEDIUM -> files > 1 || complexTask.containsMatchIn(prompt)
        null -> files > 1 || units >= 600 || complexTask.containsMatchIn(prompt)
    }
    val short = !complex && !edit && units <= 160 && (risk == null || risk == Risk.LOW)
    val candidates = available.filter {
        !it.publicCatalog && it.specialty == null && it.textInput && it.textOutput != false && (!normal.officialOpenAI || it.chatFill) && (!images || it.acceptsImages == true) &&
            (it.contextLength == null || it.contextLength >= maxOf(Context.windowLimits.first, units + 1024))
    }
    if (candidates.isEmpty()) throw ServiceProblem(if (images) "当前可用模型中没有声明支持图片的模型。"
        else "没有可自动选择的模型，请刷新列表或检查模型权限。")

    fun levels(model: ModelInfo): List<Effort> {
        val allowed = normal.copy(model = model.id).chatEfforts(model)
        return model.effortLevels.filter { it in allowed }.ifEmpty { allowed }
    }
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
        }.thenBy { complex && (risk == Risk.HIGH || it.effortLevels.isEmpty()) && lightweight.containsMatchIn(it.id) }.thenBy { model ->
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
    val fallback = if (risk == Risk.MEDIUM || risk == Risk.HIGH)
        listOf(Effort.MINIMAL, Effort.LOW, Effort.HIGH, Effort.XHIGH, Effort.MAX) else emptyList()
    val effort = (preference + fallback).firstOrNull { it in supported } ?: supported.first()
    return normal.copy(model = chosen.id, effort = effort)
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
private val restructure = Regex("""(?i)跨模块|跨文件|多文件|多个模块|各模块|重构|重命名|改(?:个)?名|更名为|迁移|同步所有|移动文件|(?:拆分|移)[^\n]{0,16}(?:文件|模块)|refactor|rename|migrat|multi[- ](file|module)|across (all |the )?(files|modules)""")
private val extraction = Regex(
    """(?i)(?:抽取|提取|抽离)[^，。；!?\n]{0,128}?(?:到|至|成|为|放入)\s*(?:(?:一个|单独的?|独立的?|新的?|已有的?|公共的?|共享的?|共用的?)\s*){0,3}(?:文件(?!名)|模块|函数|方法|类)|""" +
        """\bextract\b[^.;!?\n]{0,128}?\b(?:into|to|as)\s+(?:(?:a|an|the|new|shared|separate|common)\s+){0,4}(?:file|module|function|method|class)\b""")
private val locate = Regex("""(?i)调用方|调用者|调用行|调用点|谁在调用|(?:哪些地方|哪里|何处)(?:使用|调用|引用)|(?:所有|全部)(?:实际|真正|直接|间接)?(?:调用|引用|使用)|调用链|引用位置|定位|哪些文件|定义和|定义与|find (all|usage)|call(er| site)|invocations|references|usages""")
private val relocated = Regex("""(?i)(?:文件|目录|模块|包)(?:移到|移至|挪到|搬到|迁至)|(?:移除|删除|删掉|移动|挪到|移到|移至|搬到)[^\n]{0,32}(?:文件|目录|模块|[\w.-]+/|\w+\.\w{1,8}\b)|\b(?:move|remove|delete)\b[^\n]{0,40}\b(?:file|folder|directory|module|package)s?\b""")
private val contractChange = Regex("""(?i)(?:修改|更改|调整|增加|改变|扩展|移除|取消|不保留|废弃|替换).{0,16}(?:公开接口|旧接口|接口参数|方法签名|函数签名|接口签名|公共\s*API)|(?:接口|签名|\bAPI\b).{0,10}(?:改为|改成|新增参数|增加参数|废弃)|\b(?:change|alter|modify|extend|remove|replace|drop)\b.{0,28}\b(?:signature|public api|old api|interface)\b""")
private val reorder = Regex(
    """(?i)(?:参数|入参|形参|实参)(?:的)?(?:顺序|次序|位置)(?:需要|要|请|得)?(?:改|换|互换|对调|调整|倒过来)|""" +
        """(?:交换|对调|互换|调换|重排).{0,24}(?:形参|实参|入参|参数)|""" +
        """\b(?:swap|reorder|reverse)\b.{0,30}\b(?:parameters|arguments)\b""")
private val callerChange = Regex("""(?i)(?:更新|调整|适配|修正|同步|修改).{0,18}(?:调用[方处点者]|调用代码|消费者|使用方|入口)|(?:调用[方处点者]|使用方).{0,12}(?:同步|更新|适配|一起改)|\b(?:adapt|update|adjust|change)\b.{0,32}\b(?:callers?|consumers?|call ?sites?)\b""")
private val replaceApi = Regex("""(?i)替换|接口|签名|\breplace\b""")
private val replacementCall = Regex("""(?i)(?:替换[成为]|换[成为]|改[成为]|\b(?:with|to)\s+)[ \t]*[\x60]?[a-z_][\w.]*\s*\(""")
// A function handoff may be described entirely in terms of callers or a compatibility wrapper.
private val handoff = Regex("""(?i)(?:都|均|一并|全部|同时|一起).{0,6}(?:改用|切换到|改调|改为调用|走).{0,20}(?:入口|方法|函数|接口|实现|服务|\w+\s*\()|(?:入口|方法|函数|接口|调用点|调用方).{0,24}(?:改用|改调|切换到|转用)|\b(?:switch|redirect|move|convert)\b.{0,32}\b(?:callers?|call sites?|entry points?|consumers?)\b""")
private val delegation = Regex("""(?i)(?:旧|原|老|原有|已有)\s*(?:方法|函数|入口|接口|签名|API).{0,36}(?:转调|转发|委托|委派|包装|适配层|改调|调用新)|\b(?:old|original|existing|legacy|public)\s+(?:method|function|api|signature|entry point)\b.{0,48}\b(?:delegate\w*|wrap\w*|forward\w*)\b""")
private fun restructuring(text: String) = restructure.containsMatchIn(text) || extraction.containsMatchIn(text) ||
    relocated.containsMatchIn(text) ||
    contractChange.containsMatchIn(text) || reorder.containsMatchIn(text) || callerChange.containsMatchIn(text) ||
    handoff.containsMatchIn(text) || delegation.containsMatchIn(text) ||
    (replacementCall.containsMatchIn(text) && replaceApi.containsMatchIn(text))
private val indirect = Regex("""(?i)别名|跨模块|跨文件|跨包|跨项目|alias(?:es)?\b|across (?:\w+ )?(?:files|modules|packages)|(?:局部|静态)导入|延时加载|延迟加载|全限定|方法引用|同名遮蔽|命名冲突|遮蔽|(?:local|static) import|fully qualified|shadowing|method reference|委托|间接调用|动态分派|多态|重载|反射|递归[^\n]{0,16}影响|delegate|indirect call|overload|dynamic dispatch|recurs\w{0,5} [^\n]{0,16}impact""")
private val clarify = Regex("""(?i)向我确认|先问我|请先澄清|只(?:需|用)[^\n]{0,12}(?:提问|确认)|ask me (?:first|to clarify)|clarify before""")
private val fragileBoundary = Regex("""(?i)代理对|字素簇?|码点|表情[^\n]{0,10}截断|闰年|夏令时|跨时区|区间[^\n]{0,10}(?:合并|并集|重叠)|surrogate pair|grapheme|code point|leap year|daylight saving|overlapping intervals""")
private val deduplicate = Regex("""(?i)去重|消除重复|deduplicat|de-dup""")
private val transformKeys = Regex("""(?i)分组|归一化|大写|小写|group by|case[- ]insensitive|lowercase|uppercase|normaliz""")
private val interactingRules = Regex("""(?i)(?:平分|同分|并列|相同|相等|重复时).{0,22}(?:升序|降序|原顺序|先后|胜出|优先|保持|排序)|(?:去重|消除重复).{0,16}(?:截|上限|前\s*\w|limit)|(?:解析|转换).{0,28}(?:非法|异常|无效).{0,20}(?:范围|以外|上下限)|(?:相邻|极值).{0,10}(?:绝对差|最大差)|(?:误丢|保留).{0,10}(?:None|null).{0,8}(?:零|0)|casefold|tie[- ]break|preserve.{0,16}(?:relative|original) order""")
private fun fragileEdit(text: String) = fragileBoundary.containsMatchIn(text) || interactingRules.containsMatchIn(text) ||
    (deduplicate.containsMatchIn(text) && transformKeys.containsMatchIn(text))
private val invocation = Regex("""(?<![\w$])[\p{L}_][\w$]{0,99}\s*\(""")
private val predictValue = Regex(
    """(?i)推演|推算|求值|计算结果|(?:逐个|依次|分别|手动)计算|(?:返回|输出|打印|结果)(?:值)?(?:是|为|会)?(?:什么|多少|哪)|""" +
        """\b(?:what|which)\b[^\n?]{0,140}\b(?:returns?|outputs?|prints?|result|value)\b""")
private val subtleRead = Regex("""(?i)闭包|共享[^\n]{0,10}(?:内存|引用)|(?:数组|视图)[^\n]{0,8}共享|(?:走|进入|命中)[^\n]{0,10}分支|closure|shared (?:memory|reference)""")
private val diagnose = Regex("""(?i)排查|根因|诊断|排障|\b(?:debug|diagnose|troubleshoot|root cause)\b""")
private val recover = Regex("""(?i)上次|上一条|刚才|继续修|纠正|仍然|(?:仍|依然|还是)(?:有问题|报错|失败|没通过|不通过|不对)|之前提到|still (?:fails?|failing|broken)|previous (attempt|answer)|try again|as discussed""")
private val conventions = Regex("""(?i)同包|惯例|风格|package style|conventions?""")
private val describe = Regex("""(?i)解释|说明|讲解|总结|什么|含义|注释|文档|翻译|explain|summari[sz]e|comments?|docstring""")

data class RouteTarget(val endpoint: Endpoint, val model: ModelInfo?, val window: Int, val rates: TokenRates?)
enum class UpgradeTiming { NEVER, IMMEDIATE, DELAYED }

data class RouteDecision(val first: RouteTarget, val kind: String, val risk: Risk, val reason: String?,
                         val upgrades: Map<RoundIssue, RouteTarget> = emptyMap(),
                         val excluded: Map<String, Int> = emptyMap(),
                         val upgradeTiming: UpgradeTiming = UpgradeTiming.DELAYED) {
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
    val sensitiveEdit = input.edit && (input.sensitiveFollowUp || sensitive.containsMatchIn(prompt) || fragileEdit(prompt))
    val kind = when {
        refactor -> "refactor"
        clarification || recover.containsMatchIn(prompt) -> "recovery"
        retrieval -> "retrieval"
        !input.edit -> "qa"
        !sensitiveEdit && conventions.containsMatchIn(prompt) -> "style"
        else -> "fix"
    }
    val risk = when {
        sensitiveEdit || refactor || input.edit && input.files > 1 -> Risk.HIGH
        clarification -> Risk.LOW
        indirectLookup -> Risk.HIGH
        !input.edit && diagnose.containsMatchIn(prompt) &&
            (input.files > 1 || indirect.containsMatchIn(prompt) || sensitive.containsMatchIn(prompt)) -> Risk.HIGH
        kind == "retrieval" || kind == "recovery" -> Risk.MEDIUM
        kind == "qa" && (subtleRead.containsMatchIn(prompt) ||
            predictValue.containsMatchIn(prompt) && invocation.containsMatchIn(prompt)) -> Risk.MEDIUM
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
        val info = available.find { it.id == selected.model }
        if (info != null && (!info.textInput || info.textOutput == false))
            throw ServiceProblem("当前模型不支持文本输入或输出，请选择对话模型。")
        if (input.images > 0 && info?.acceptsImages == false)
            throw ServiceProblem("当前模型不支持图片，请切换到视觉模型。")
        if (selected.effort !in selected.chatEfforts(info))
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
            m.publicCatalog -> "access"
            m.id == AUTO_MODEL || m.specialty != null || (selected.officialOpenAI && !m.chatFill) ||
                !m.textInput || m.textOutput == false -> "endpoint"
            input.images > 0 && m.acceptsImages != true -> "image"
            target(selected.copy(model = m.id), m).window < minWindow -> "context"
            else -> return@filter true
        }
        excluded[reason] = (excluded[reason] ?: 0) + 1
        false
    }.sortedBy { it.id }
    if (viable.isEmpty()) throw ServiceProblem(when {
        excluded["access"] == available.size -> "只有公开目录，无法确认当前账号权限。请手动选择模型。"
        available.isEmpty() -> "当前目录没有候选模型，请刷新或检查模型权限。"
        input.images > 0 && available.none { it.acceptsImages == true } -> "当前可用模型中没有声明支持图片的模型。"
        else -> "没有符合任务类型和上下文容量要求的模型，请检查窗口大小或缩减附件。"
    })
    val now = System.currentTimeMillis()
    val intent = when (kind) {
        "retrieval" -> "定位引用"
        "refactor" -> "重构"
        "style" -> "同包实现"
        "recovery" -> "后续纠错"
        "fix" -> "逻辑修改"
        else -> "问答"
    }
    val prefix = "$intent · ${risk.label} · "
    fun fallback(scope: String? = null): RouteDecision {
        val chosen = route(input.edit, prompt, input.files, input.images > 0, viable, risk)
        val first = target(chosen, viable.first { it.id == chosen.model })
        val tariff = first.model?.tariff ?: officialTariff(chosen)
        val missing = first.rates == null && tariff?.rates(1024, now) == null
        val basis = when {
            viable.size == 1 -> "仅一个候选"
            scope != null -> scope
            missing -> "无可比样本，按能力选择"
            else -> "无可比样本，按能力和价格选择"
        }
        val reason = prefix + basis + if (missing) " · 价格未知" else ""
        return RouteDecision(first, kind, risk, reason, excluded = excluded)
    }
    // Text-only execution questions do not measure vision or conversational summaries.
    if (input.images > 0) return fallback("图像任务，按能力选择")
    if (kind == "qa" && risk == Risk.LOW) return fallback("普通问答，优先轻量档")
    if (viable.size == 1) return fallback()
    val stats = evidence ?: RouteEvidence.bundled
    val direct = selected.officialOpenAI || selected.backend == Backend.DEEPSEEK
    fun byCapability(): RouteDecision? {
        if (!direct) return null
        val candidates = viable.map { target(selected.copy(model = it.id), it) }
        return directRoute(candidates, risk, kind, policy, now)
    }
    val measured = viable.flatMap { info ->
        if (direct && info.parameters?.contains("tools") != true) return@flatMap emptyList()
        // Auto has not picked a reasoning effort yet. Only score exact supported model/level pairs.
        val e = selected.copy(model = info.id, effort = Effort.DEFAULT)
        stats.scores(e, info, kind).map { score ->
            val choice = target(e.copy(effort = score.effort), info)
            RatedTarget(choice, score, score.cost(choice, now))
        }
    }
    val tested = if (risk == Risk.LOW) measured else measured.filter { it.score.effort != Effort.NONE }
    if (tested.map { it.target.endpoint.model }.distinct().size < 2 || tested.map { it.score.trials }.distinct().size != 1) {
        byCapability()?.let { return it.copy(reason = prefix + "可比样本不足 · " + it.reason, excluded = excluded) }
        return fallback()
    }
    val best = tested.maxOf { it.score.passed }
    if (direct && best < 6) return fallback("同类开发题多数失败，按能力选择")
    val pool = tested.filter { it.score.passed >= best - 1 && it.score.successes > 0 }
    if (best == 0 || pool.isEmpty()) return fallback()
    if (risk == Risk.HIGH && pool.any { it.score.stable == null }) return fallback()
    val priced = pool.all { it.cost != null }
    if (risk == Risk.LOW && !priced) return fallback()
    // Compare like-for-like evidence before price. A one-vote lead in 36 trials can be sampling noise.
    val leaders = pool.filter { it.score.passed == best }
    val topStable = leaders.maxOf { it.score.stable ?: 0 }
    val topWins = leaders.maxOf { it.score.successes }
    val finalists = when {
        !priced || risk == Risk.LOW -> pool
        risk == Risk.HIGH -> leaders.filter {
            it.score.stable!! >= topStable - 1 && it.score.successes >= topWins - 1
        }
        else -> pool.filter {
            (it.score.stable ?: 0) >= topStable - 2 && it.score.successes >= topWins - it.score.trials - 1
        }
    }
    val quality = compareByDescending<RatedTarget> { it.score.passed }
        .thenByDescending { it.score.stable ?: 0 }.thenByDescending { it.score.successes }
    val order = (if (priced) compareBy<RatedTarget> { it.cost }.then(quality) else quality)
        .thenBy { it.score.latencyMs }.thenBy { it.target.endpoint.model }.thenBy { it.score.effort }
    val reliable = if (risk == Risk.HIGH) stableLeaders(leaders, stats) else emptyList()
    val cheapest = finalists.minWithOrNull(order) ?: leaders.minWith(quality.then(order))
    val winner = reliable.minWithOrNull(order) ?: if (priced && risk == Risk.HIGH) finalists.filter {
        it.cost!! <= cheapest.cost!! * 1.10 && it.score.stable!! > cheapest.score.stable!! &&
            it.score.successes >= cheapest.score.successes
    }.minWithOrNull(quality.then(order)) ?: cheapest else cheapest
    val mayUpgrade = priced && risk == Risk.HIGH && policy == RoutePolicy.ADAPTIVE
    val validated = if (mayUpgrade)
        alternatives(winner, pool, order) else emptyMap()
    // Preserve a same-service backup only for an unmeasured higher effort. Never transfer
    // lower-effort failures or successes to it, or override a supplied comparison matrix.
    val provisional = if (mayUpgrade && direct && evidence == null && validated.isEmpty()) {
        byCapability()?.takeIf { it.endpoint == winner.target.endpoint }?.upgrades?.filterValues { backup ->
            measured.none { it.target.endpoint == backup.endpoint }
        }.orEmpty()
    } else emptyMap()
    val basis = when (risk) {
        Risk.LOW -> "达标后优先成本"
        Risk.MEDIUM -> "通过与稳定性接近时优先成本"
        Risk.HIGH -> "优先通过率和稳定性"
    }
    val strength = winner.score.stable?.let { " · 同类稳定 $it/12" }.orEmpty()
    val origin = if (direct && evidence == null) "直连开发卷 · " else ""
    val alternative = provisional.values.firstOrNull()?.let { " · ${it.endpoint.model} 备选效果未验证" }.orEmpty()
    val reason = prefix + origin + (if (priced) basis else "部分价格未知，优先质量") + strength + alternative
    return RouteDecision(winner.target, kind, risk, reason, validated.ifEmpty { provisional }, excluded)
}

// A 12-task group often has several perfect scores. On high-risk work break ties
// using repeatability across the full development matrix before comparing price.
private fun stableLeaders(leaders: List<RatedTarget>, evidence: RouteEvidence): List<RatedTarget> {
    val stable = leaders.maxOf { it.score.stable!! }
    val consistent = leaders.filter { it.score.stable == stable }
    val wins = consistent.maxOf { it.score.successes }
    val peers = consistent.filter { it.score.successes == wins }
    val breadth = peers.map { evidence.stableTasks(it.target.endpoint) ?: return emptyList() }
    val cutoff = breadth.max() - 6 // allow one fewer stable task per 12-task category
    return peers.filterIndexed { i, _ -> breadth[i] >= cutoff }
}

internal val upgradeIssues = setOf(RoundIssue.EDIT_FORMAT, RoundIssue.EDIT_ANCHOR, RoundIssue.JAVA_DIAGNOSTIC,
    RoundIssue.PYTHON_IMPORT, RoundIssue.TOOL_ARGUMENTS, RoundIssue.TOOL_BATCH)

// Unmeasured direct profiles require current prices and tool support on this service.
private fun directRoute(candidates: List<RouteTarget>, risk: Risk, kind: String, policy: RoutePolicy,
                        now: Long): RouteDecision? {
    val prices = candidates.mapNotNull { target ->
        val info = requireNotNull(target.model)
        if (info.parameters?.contains("tools") != true) return@mapNotNull null
        val rates = target.rates ?: officialTariff(target.endpoint)?.rates(1024, now) ?: return@mapNotNull null
        target to rates
    }.toMap()
    fun levels(target: RouteTarget): List<Effort> {
        val supported = target.endpoint.chatEfforts(target.model)
        val declared = requireNotNull(target.model).effortLevels
        return supported.filter { declared.isEmpty() || it in declared }
    }
    fun RouteTarget.at(level: Effort) = copy(endpoint = endpoint.copy(effort = level))
    val cost = compareBy<RouteTarget> { prices.getValue(it).run { input * 4.toBigDecimal() + output } }
    val capacity = compareBy<RouteTarget> { lightweight.containsMatchIn(it.endpoint.model) }.then(cost)
    val high = risk == Risk.HIGH
    val order = if (high) compareByDescending<RouteTarget> { it.endpoint.codexResponses }.then(capacity) else cost
    fun initial(t: RouteTarget) = when {
        !high -> Effort.LOW
        t.endpoint.codexResponses -> Effort.MEDIUM
        else -> Effort.HIGH
    }
    val eligible = prices.keys.filter { initial(it) in levels(it) }
    if (eligible.size < 2) return null
    val first = eligible.minWith(order)
    val primary = first.at(initial(first))
    val alternatives = if (high && policy == RoutePolicy.ADAPTIVE) {
        val base = prices.getValue(first)
        val next = eligible.filter { candidate ->
            val rates = prices.getValue(candidate)
            differentModel(first.endpoint, candidate.endpoint) &&
                rates.input <= base.input * 6.toBigDecimal() && rates.output <= base.output * 6.toBigDecimal()
        }.sortedWith(capacity).firstNotNullOfOrNull { candidate ->
            val level = levels(candidate).filter { it > primary.endpoint.effort }.minOrNull()
            level?.let { candidate.at(it) }
        }
        if (next == null) emptyMap() else upgradeIssues.associateWith { next }
    } else emptyMap()
    val basis = if (high) "直连规则，优先代码推理" else "直连规则，低档推理优先成本"
    val reason = basis + alternatives.values.firstOrNull()?.let { " · 纠错备选 ${it.endpoint.model}" }.orEmpty()
    return RouteDecision(primary, kind, risk, reason, alternatives)
}

// An alias and its dated snapshot can resolve to the same deployment.
private fun differentModel(first: Endpoint, next: Endpoint) = if (first.officialOpenAI)
    Catalog.openAIFamily(first.model) != Catalog.openAIFamily(next.model) else first.model != next.model

// Only a local validator can trigger one of these alternatives. Unseen errors require
// a stronger record in the same task class, not just a higher price or effort level.
private fun alternatives(first: RatedTarget, pool: List<RatedTarget>, order: Comparator<RatedTarget>): Map<RoundIssue, RouteTarget> {
    val candidates = pool.filter {
        differentModel(first.target.endpoint, it.target.endpoint) && it.score.trials == 3 &&
            it.score.stable!! >= first.score.stable!! - 2 && it.cost!! <= first.cost!! * 6
    }
    return buildMap {
        for (issue in upgradeIssues) {
            val count = first.score.issues[issue] ?: 0
            val next = candidates.filter {
                val other = it.score
                val failures = other.issues[issue] ?: 0
                val stronger = other.passed >= first.score.passed && other.successes > first.score.successes &&
                    other.stable!! >= first.score.stable!!
                count - failures >= 2 || (failures == 0 && stronger)
            }.minWithOrNull(compareBy<RatedTarget> { it.score.issues[issue] ?: 0 }.then(order))
            if (next != null) put(issue, next.target)
        }
    }
}
