package dev.luke.assistant

fun calibratedRoutingChecks(verify: (Boolean) -> Unit) {
    directRoutingChecks(verify)
    val service = Backend.OPENROUTER
    val auto = Config(chat = Profile(service, service.base, AUTO_MODEL))
    fun offer(id: String, input: String, output: String, hits: String, vararg levels: Effort) =
        ModelInfo(id, parameters = setOf("structured_outputs", "reasoning"), contextLength = 1048576,
            effortLevels = levels.toList(), tariff = Tariff("USD", "test") { _, _ ->
                TokenRates(input.toBigDecimal(), output.toBigDecimal(), hits.toBigDecimal())
            })
    val flash = offer("deepseek/deepseek-v4.1-flash-1214", "0.03", "0.12", "0.0006",
        Effort.NONE, Effort.LOW, Effort.HIGH, Effort.MAX)
    val kimi = offer("moonshotai/kimi-k3.2-flash", "0.3", "1.2", "0.006",
        Effort.LOW, Effort.MEDIUM, Effort.HIGH, Effort.XHIGH, Effort.MAX)
    val glm = offer("z-ai/glm-5.4", "0.89", "2", "0.165", Effort.LOW, Effort.HIGH, Effort.MAX)
    val models = listOf(flash, kimi, glm)
    val rename = RouteInput(true, "重命名公开服务并同步所有跨模块调用方", files = 1)
    val publicList = models.map { it.copy(publicCatalog = true) }
    verify(runCatching { auto.decide(rename, publicList) }.exceptionOrNull() is ServiceProblem)
    verify(auto.decide(rename, publicList.drop(1) + flash).first.endpoint.model == flash.id)
    verify(auto.withModel(kimi.id, false).decide(rename, publicList).first.endpoint.model == kimi.id)
    val login = RouteInput(true, "修复鉴权绕过并补单元测试", files = 1)
    val style = RouteInput(true, "按同包惯例实现格式化函数", files = 1)
    val lookup = RouteInput(false, "查出 Parser 的声明和所有调用行，注意导入别名", files = 1)
    val math = RouteInput(false, "按当前实现依次计算 cost(2) 和 cost(4) 的值", files = 1)
    val callers = auto.decide(lookup, models)
    val primary = auto.decide(rename, models)
    verify(primary.risk == Risk.HIGH && primary.endpoint.model == kimi.id)
    verify(primary.reason?.contains("稳定") == true)
    verify(primary.endpoint == auto.decide(rename, models.reversed()).endpoint)
    verify(primary.endpoint == auto.decide(rename, models, RoutePolicy.RISK).endpoint)
    verify(auto.decide(rename, models, RoutePolicy.RISK).upgrades.isEmpty())
    verify(primary.upgrades.values.any { it.endpoint.model == glm.id })
    verify(primary.upgrades.all { (why, other) -> why in upgradeIssues && other.endpoint.base == service.base &&
        other.endpoint.model != primary.endpoint.model && other.endpoint.effort in other.endpoint.chatEfforts(other.model) })
    verify(auto.decide(rename, listOf(flash, glm)).endpoint.model == glm.id)
    verify(auto.decide(rename, listOf(flash, glm, kimi.copy(contextLength = 512))).endpoint.model == glm.id)
    verify(auto.decide(style, models).let { it.risk == Risk.LOW && it.endpoint.model == flash.id && it.upgrades.isEmpty() })
    verify(auto.decide(login, models).let { it.risk == Risk.HIGH && it.kind == "fix" && it.endpoint.model == kimi.id })
    verify(callers.kind == "retrieval" && callers.risk == Risk.HIGH && callers.endpoint.model == kimi.id)
    verify(auto.decide(math, models).let { it.kind == "qa" && it.risk >= Risk.MEDIUM && it.endpoint.thinking })
    verify(auto.decide(RouteInput(false, "What does the call to calculate(2) return?"), models).risk == Risk.MEDIUM)
    verify(auto.decide(RouteInput(false, "一句话说明 calculate() 的名字含义"), models).let {
        it.risk == Risk.LOW && it.endpoint.effort != Effort.MAX
    })
    verify(auto.decide(RouteInput(false, "定位 build 模块里的单个定义"), models).let {
        it.risk == Risk.MEDIUM && it.endpoint.effort != Effort.NONE
    })
    verify(auto.decide(RouteInput(false, "列出 parse 的所有引用，包括局部别名调用"), models).risk == Risk.HIGH)
    verify(auto.decide(RouteInput(false, "Find all callers across files including import aliases"), models).risk == Risk.HIGH)
    verify(auto.decide(RouteInput(false, "explain what an alias means"), models).risk == Risk.LOW)
    verify(auto.decide(RouteInput(true, "修复排序并补充单元测试"), models).kind == "fix")
    verify(auto.decide(RouteInput(true, "按同包风格修复重复扣款"), models).kind == "fix")
    verify(auto.decide(RouteInput(false, "定位 load() 的递归间接调用"), listOf(
        flash.copy(effortLevels = listOf(Effort.NONE, Effort.MAX)))).endpoint.effort == Effort.MAX)
    for (text in listOf("把 currentOwner 改名为 activeOwner，更新调用", "给 Repo 里的 load 方法改个名并同步引用")) {
        verify(auto.decide(RouteInput(true, text), models).let { it.kind == "refactor" && it.risk == Risk.HIGH })
    }
    for (text in listOf("谁在调用这个方法？", "帮我列出全部使用位置", "查出所有直接调用 parse 的地方")) {
        verify(auto.decide(RouteInput(false, text), models).kind == "retrieval")
    }
    verify(auto.decide(RouteInput(false, "哪些地方使用了静态导入的 foo？"), models).risk == Risk.HIGH)
    verify(auto.decide(RouteInput(false, "解释 Kotlin 引用类型和调用约定"), models).risk == Risk.LOW)
    val broadStyle = auto.decide(style.copy(files = 3), models)
    verify(broadStyle.kind == "style" && broadStyle.risk == Risk.HIGH &&
        broadStyle.endpoint.model == glm.id && broadStyle.endpoint.effort == Effort.MAX)
    verify(auto.decide(style.copy(files = 3), listOf(kimi, flash)).endpoint.model == kimi.id)
    verify(auto.decide(RouteInput(false, "你好"), models).let { it.risk == Risk.LOW && !it.endpoint.thinking })
    verify(auto.decide(RouteInput(false, "What does parseDate do?"), models).endpoint.effort == Effort.NONE)
    verify(auto.decide(RouteInput(false, "排查多模块间异步竞态的根因"), models).let {
        it.risk == Risk.HIGH && it.endpoint.thinking
    })
    val follow = RouteInput.from(true, "测试仍失败，帮我再查一下", listOf(
        Exchange("修复支付幂等", "好的", service.base, AUTO_MODEL, emptyList(), true, true)), emptyList(), null)
    verify(auto.decide(follow, models).let { it.kind == "recovery" && it.risk == Risk.HIGH })
    verify(auto.decide(RouteInput(true, "The test is still failing after that fix"), models).kind == "recovery")
    verify(auto.decide(RouteInput(true, "上次失败后需要迁移公开接口"), models).kind == "refactor")
    val other = models.map { it.copy(id = it.id + "-other") }
    val fallback = auto.decide(rename, other)
    verify(fallback.upgrades.isEmpty() && fallback.reason?.contains("无可比") == true)
    verify(fallback.endpoint.model == other[2].id)
    verify(auto.decide(rename, models.map { it.copy(effortLevels = listOf(Effort.LOW)) })
        .endpoint.effort == Effort.LOW)
    val manual = auto.withModel(flash.id, true).withEffort(Effort.NONE, editing = true, info = flash)
    verify(manual.decide(rename, models).let { it.endpoint == manual.forMode(true) && it.upgrades.isEmpty() })
    val picture = auto.decide(rename.copy(images = 1), listOf(flash, glm, kimi.copy(inputs = setOf("image","text"))))
    verify(picture.endpoint.model == kimi.id && picture.upgrades.isEmpty())
    val imageOnly = flash.copy(textOutput = false)
    verify(auto.decide(style, listOf(kimi, imageOnly)).endpoint.model == kimi.id)
    verify(runCatching { auto.decide(style, listOf(imageOnly)) }.exceptionOrNull() is ServiceProblem)
    val different = Config(chat = Profile(Backend.COMPATIBLE, "https://other.test/v1", AUTO_MODEL))
    verify(different.decide(rename, models).let { it.upgrades.isEmpty() && it.reason?.contains("无可比") == true })
}

private fun directRoutingChecks(verify: (Boolean) -> Unit) {
    val simple = RouteInput(false, "一句话解释 total() 的用途", files = 1)
    val lookup = RouteInput(false, "找出 orderId 的所有引用", files = 1)
    val edit = RouteInput(true, "跨模块重构登录验证，更新所有调用方", files = 2)
    for ((service, light, strong) in listOf(
        Triple(Backend.COMPATIBLE, "gpt-5.4-mini", "gpt-5.3-codex"),
        Triple(Backend.DEEPSEEK, "deepseek-flash", "deepseek-v4-pro")
    )) {
        val auto = Config(chat = Profile(service, service.base, AUTO_MODEL))
        val parsed = Catalog.parse("""{"data":[{"id":"$light"},{"id":"$strong"}]}""", service)
        val gpt = service == Backend.COMPATIBLE
        val models = if (gpt) Catalog.openAIModels(parsed) else parsed
        val brief = auto.decide(simple, models)
        verify(brief.endpoint.model == light && !brief.endpoint.thinking && brief.upgrades.isEmpty())
        val style = auto.decide(RouteInput(true, "按同包风格补一条注释", files = 1), models)
        verify(style.risk == Risk.LOW && style.endpoint.model == light && style.upgrades.isEmpty())
        val medium = auto.decide(lookup, models)
        verify(medium.endpoint.model == light && medium.endpoint.effort == Effort.LOW && medium.upgrades.isEmpty())
        val plan = auto.decide(edit, models)
        verify(plan.endpoint.model == strong && plan.endpoint.effort == if (gpt) Effort.MEDIUM else Effort.HIGH)
        verify(plan.endpoint.usesResponses == gpt && plan.reason?.contains("直连开发卷") == true)
        verify(plan.reason.orEmpty().contains("同类稳定") && plan.reason.orEmpty().contains("备选效果未验证"))
        verify(medium.reason.orEmpty().contains("直连开发卷") && medium.reason.orEmpty().contains("12/12"))
        val restricted = auto.decide(edit, models.map { if (it.id == strong) it.copy(parameters = emptySet()) else it })
        verify(restricted.upgrades.isEmpty() && restricted.reason?.contains("直连开发卷") == false)
        verify(plan.upgradeTiming == UpgradeTiming.DELAYED && plan.upgrades.keys == upgradeIssues)
        val next = plan.upgrades.getValue(RoundIssue.EDIT_ANCHOR)
        verify(next.endpoint.model == light && next.endpoint.keyId == plan.endpoint.keyId)
        verify(next.endpoint.effort == if (gpt) Effort.HIGH else Effort.MAX)
        verify(next.endpoint.uri(true).path.endsWith("/chat/completions"))
        for (e in listOf(plan.endpoint, next.endpoint)) {
            val json = com.google.gson.JsonParser.parseString(Client.payload(e, listOf(Turn("user", "test")), null)).asJsonObject
            val level = if (e.usesResponses) json.getAsJsonObject("reasoning")["effort"] else json["reasoning_effort"]
            verify(json["model"].asString == e.model && level.asString == e.effort.name.lowercase())
            verify(json.has("input") == e.usesResponses && json.has("messages") != e.usesResponses)
            if (!gpt) verify(json.getAsJsonObject("thinking")["type"].asString == "enabled")
        }
        verify(auto.decide(edit, models.reversed()) == plan)
        val noSwitch = auto.decide(edit, models, RoutePolicy.RISK)
        verify(noSwitch.endpoint == plan.endpoint && noSwitch.upgrades.isEmpty())
        verify(auto.withModel(light, true).decide(edit, models).upgrades.isEmpty())
        verify(auto.decide(edit, models.take(1)).upgrades.isEmpty())
        val vision = models.map { it.copy(inputs = setOf("text", "image")) }
        verify(auto.decide(edit.copy(images = 1), vision).upgrades.isEmpty())
        val other = models.single { it.id == light }
        val main = models.single { it.id == strong }
        verify(auto.decide(edit, listOf(main, other.copy(contextLength = 512))).upgrades.isEmpty())
        verify(auto.decide(edit, listOf(main, other.copy(effortLevels = listOf(Effort.LOW)))).upgrades.isEmpty())
        verify(auto.withPrice(next.endpoint, PriceFields("200", "500")).decide(edit, models).upgrades.isEmpty())
        // Exact direct evidence supersedes rules, including the veto when no alternative qualifies.
        val backend = service.name.lowercase()
        val usage = List(36) { """{"input":500,"output":100,"cachedInput":0}""" }.joinToString(",")
        fun score(id: String, level: Effort, passed: Int) = """
            {"backend":"$backend","base":"${service.base}","model":"$id","kind":"refactor",
             "effort":"$level","count":12,"trials":3,"passed":$passed,"stable":$passed,
             "successes":${3*passed},"latencyMs":500,"issues":{},"usages":[$usage]}"""
        val fixture = RouteEvidence.parse("""{"version":1,"split":"dev","suite":"test","profiles":[
            ${score(light, Effort.LOW, 12)},${score(strong, plan.endpoint.effort, 11)}]}""")
        val calibrated = auto.decide(edit, models, evidence = fixture)
        verify(calibrated.endpoint.model == light && calibrated.endpoint.effort == Effort.LOW)
        verify(calibrated.reason?.contains("稳定") == true && calibrated.upgrades.isEmpty())
        if (gpt) {
            val snapshot = main.copy(id = "$strong-2026-01-01")
            verify(auto.decide(edit, listOf(main, snapshot)).upgrades.isEmpty())
            val more = Catalog.openAIModels(listOf(ModelInfo("gpt-5.4"), ModelInfo("text-embedding-3-small")))
            verify(auto.decide(edit, models + more).upgrades[RoundIssue.EDIT_FORMAT]?.endpoint?.model == "gpt-5.4")
            val proxy = Config(chat = Profile(service, "https://other.test/v1", AUTO_MODEL))
            verify(proxy.decide(edit, models).upgrades.isEmpty())
        }
    }
}
