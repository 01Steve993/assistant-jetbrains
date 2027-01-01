package dev.luke.assistant

internal fun capabilityChecks(verify: (Boolean) -> Unit) {
    val record = """{"id":"deepseek-flash","context_window":12000,"max_output_tokens":1234,
        "input_modalities":["text"],"output_modalities":["text"],"effort":{"supported_levels":["high","low"]}}"""
    val ds = Catalog.parse("""{"data":[$record]}""", Backend.DEEPSEEK).single()
    verify(ds.maxCompletionTokens == 1234)
    val fixed = Config(chat = Profile(Backend.DEEPSEEK, Backend.DEEPSEEK.base, ds.id))
    val selected = fixed.target(true)
    verify(selected.chatEfforts(ds) == listOf(Effort.NONE, Effort.HIGH, Effort.LOW))
    verify(runCatching { fixed.withEffort(Effort.MAX, info = ds) }.isFailure)
    val api = fixed.decide(RouteInput(false, "Hello"), listOf(ds))
    verify(api.endpoint == selected && api.first.model == ds && api.first.window == 12000)
    verify(Messages(emptyList(), selected, false, api.first.window, model = api.first.model) { true }.output == 1234)
    verify(runCatching { fixed.decide(RouteInput(true, "查看附件", images = 1), listOf(ds)) }.exceptionOrNull() is ServiceProblem)
    val stale = fixed.withEffort(Effort.MAX)
    verify(runCatching { stale.decide(RouteInput(false, "hello"), listOf(ds)) }.exceptionOrNull() is ServiceProblem)
    val headers = listOf(401, 403, 402, 404, 500).map { Client.failure(it) }
    verify(headers.map { it.message }.distinct().size == headers.size)
    verify("认证" in headers.first().message.orEmpty() && "权限" in headers[1].message.orEmpty())
    val models = Catalog.parse("""{"data":[{"id":"speak","output_modalities":["audio"]},
        {"id":"embed","input_modalities":["audio"]},{"id":"code","input_modalities":["text"],"context_length":9000},
        {"id":"future","capabilities":{"fim":false}}]}""", Backend.COMPATIBLE)
    verify(models.filter { it.canFill }.map { it.id } == listOf("code"))
    val auto = Config(chat = Profile(Backend.COMPATIBLE, "https://demo.invalid/v1", AUTO_MODEL))
    val decision = auto.decide(RouteInput(false, "hello"), models.take(3))
    verify(decision.endpoint.model == "code" && decision.excluded == mapOf("endpoint" to 2))
    verify("价格未知" in decision.reason.orEmpty() && decision.upgrades.isEmpty())
    val onlyText = models.single { it.id == "code" }
    verify(onlyText.acceptsImages == false)
    val unknown = ModelInfo("future")
    verify(unknown.acceptsImages == null && "未声明" in unknown.description())
    val edge = auto.withModel("edge", false)
    verify(edge.decide(RouteInput(false, "hi"), emptyList()).endpoint.model == "edge")
    for (special in models.take(2)) {
        val unsupported = auto.withModel(special.id, false)
        verify(runCatching { unsupported.decide(RouteInput(false, "hi"), models) }.exceptionOrNull() is ServiceProblem)
    }
    val custom = ModelInfo("custom", effortLevels = listOf(Effort.HIGH), parameters = setOf("reasoning_effort"))
    val supported = auto.withModel(custom.id, false)
    verify(supported.target(true).chatEfforts(custom) == listOf(Effort.DEFAULT, Effort.HIGH))
    val stored = supported.withEffort(Effort.HIGH, info = custom)
    verify(stored.decide(RouteInput(false, "hi"), listOf(custom)).endpoint.effort == Effort.HIGH)
    val noEffort = custom.copy(parameters = setOf("tools"))
    verify(runCatching { stored.decide(RouteInput(false, "hi"), listOf(noEffort)) }.exceptionOrNull() is ServiceProblem)
    verify(auto.decide(RouteInput(true, "重构"), listOf(noEffort)).endpoint.effort == Effort.DEFAULT)
    val imageOpen = Catalog.parse("""{"data":[{"id":"vision","input_modalities":["image","text"],"output_modalities":["text"]}]}""", Backend.COMPATIBLE)
    verify(auto.decide(RouteInput(false, "hi", images = 1), models + imageOpen).endpoint.model == "vision")
}
