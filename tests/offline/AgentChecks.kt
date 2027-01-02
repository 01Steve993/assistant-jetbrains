package dev.luke.assistant

import com.google.gson.JsonParser
import com.intellij.testFramework.LightVirtualFile

fun agentChecks(verify: (Boolean) -> Unit) {
    val base = Config().withEffort(Effort.LOW)
    val mode = base.withModel("deepseek-v4-pro", true).withEffort(Effort.MAX, true)
    verify(mode.forMode(false) == base.target(true) && mode.target(false) == base.target(false))
    verify(mode.forMode(true).model == "deepseek-v4-pro" && mode.forMode(true).effort == Effort.MAX)
    val split = base.withEffort(Effort.HIGH, true)
    verify(split.forMode(false).effort == Effort.LOW && split.forMode(true).effort == Effort.HIGH)
    val priced = mode.withPrice(mode.forMode(true), PriceFields("1", "10", "0.1"))
    verify(priced.priceFor(mode.forMode(true))?.rates()?.output == "10".toBigDecimal())
    verify(priced.priceFor(mode.target(true)) == null)
    val other = priced.copy(chat = Profile(Backend.COMPATIBLE, "https://example.org/v1", "deepseek-v4-pro"))
    verify(other.forMode(true) == other.forMode(false) && other.priceFor(other.forMode(true)) == null)
    val flash = "deepseek-flash"
    val pro = "deepseek-v4-pro"
    val models = listOf(ModelInfo(flash), ModelInfo(pro))
    val smart = base.withModel(AUTO_MODEL, false)
    verify(base.route(true, "跨模块重构", 2, false, models) == base.forMode(true))
    verify(smart.route(false, "这段代码什么意思", 1, false, models).effort == Effort.NONE)
    val heavy = smart.route(true, "跨模块重构", 1, false, models)
    verify(heavy.model == pro && heavy.effort == Effort.HIGH && heavy.keyId == base.target(true).keyId)
    verify(smart.route(true, "改变量", 1, false, models).model == flash)
    verify(smart.route(true, "改变量", 2, false, models) == heavy)
    verify(runCatching { smart.route(false, "debug", 0, true, models) }.exceptionOrNull() is ServiceProblem)
    verify(smart.route(false, "debug", 0, false, models.take(1)).model == flash)
    verify(smart.target(false) == base.target(false))
    val gpt = Config(chat = Profile(Backend.COMPATIBLE, Backend.COMPATIBLE.base, AUTO_MODEL))
    val mini = gpt.route(false, "Explain", 0, false, Catalog.openAIModels(listOf(ModelInfo("gpt-5.4-mini"))))
    verify(mini.model == "gpt-5.4-mini" && mini.effort == Effort.NONE)
    val router = Config(chat = Profile(Backend.OPENROUTER, Backend.OPENROUTER.base, AUTO_MODEL))
    val tagged = Catalog.parse("""{"data":[
        {"id":"tiny","architecture":{"input_modalities":["text"]},"pricing":{"prompt":"0.0000001","completion":"0.0000002"}},
        {"id":"code","architecture":{"input_modalities":["text"]}},
        {"id":"full","architecture":{"input_modalities":["text","image","video","audio"]},
         "context_length":65536,"reasoning":{"supported_efforts":["low","high","unknown"]},"supported_parameters":["tools","reasoning"]},
        {"id":"sound","endpoints":["/api/v1/audio/speech"]},{"id":"tiny:batch"}]}""", Backend.OPENROUTER)
    verify(tagged.size == 3 && tagged.last().contextLength == 65536 && tagged.last().inputs?.contains("video") == true)
    verify(router.route(false, "简述", 0, false, tagged).model == "tiny")
    verify(router.route(true, "更新", 0, false, tagged).model == "code")
    verify(router.route(false, "看图片", 0, true, tagged).let { it.model == "full" && it.effort == Effort.LOW })
    verify(router.route(false, "跨文件重构", 0, false, tagged).let { it.model == "full" && it.effort == Effort.HIGH })
    verify(router.route(false, "查找所有调用位置", 1, false, tagged).model == "full")
    verify(router.route(true, "更新", 1, false, tagged + ModelInfo("general", parameters = setOf("structured_outputs"))).model == "general")
    verify(router.route(false, "hello", 0, false, listOf(tagged[0].copy(contextLength = 512), tagged.last())).model == "full")
    verify(router.withModel("tiny", true).route(true, "重构", 3, false, tagged).model == "tiny")
    verify(runCatching { router.route(false, "test", 0, false, emptyList()) }.exceptionOrNull() is ServiceProblem)
    val catalogLevels = listOf(
        ModelInfo("deepseek/deepseek-v4.1-flash-1214", effortLevels = listOf(Effort.NONE, Effort.LOW, Effort.HIGH, Effort.MAX)),
        ModelInfo("moonshotai/kimi-k3.2-flash", effortLevels = listOf(Effort.LOW, Effort.MEDIUM, Effort.HIGH, Effort.XHIGH, Effort.MAX)),
        ModelInfo("z-ai/glm-5.4", effortLevels = listOf(Effort.LOW, Effort.HIGH, Effort.MAX)))
    for (info in catalogLevels) {
        val config = router.withModel(info.id, false)
        verify(config.target(true).chatEfforts(info) == listOf(Effort.DEFAULT) + info.effortLevels)
        for (level in info.effortLevels) {
            val saved = config.withEffort(level, info = info)
            val loaded = com.google.gson.Gson().run { fromJson(toJson(saved), Config::class.java) }
            val edited = loaded.withEffort(Effort.DEFAULT, editing = true, info = info)
            verify(edited.forMode(true).effort == Effort.DEFAULT && edited.forMode(false).effort == level)
            val e = loaded.decide(RouteInput(true,"修复"), catalogLevels).endpoint
            val req = JsonParser.parseString(Client.payload(e, listOf(Turn("user","Check")), null)).asJsonObject
            verify(req["model"].asString == info.id && req["reasoning"].asJsonObject["effort"].asString == level.name.lowercase())
            verify(runCatching { saved.decide(RouteInput(false,"help"), listOf(info.copy(effortLevels = emptyList()))) }.isFailure)
        }
        verify(runCatching { config.withEffort(Effort.MINIMAL, info = info) }.isFailure)
    }
    val orEndpoint = router.target(true)
    val limits = Catalog.parse("""{"data":[
        {"id":"thinking","supported_parameters":["reasoning"],"top_provider":{"max_completion_tokens":10000}},
        {"id":"small","top_provider":{"max_completion_tokens":1536}},
        {"id":"unknown","top_provider":{"max_completion_tokens":-1}},
        {"id":"bad","top_provider":{"max_completion_tokens":"1000"}}]}""", Backend.OPENROUTER)
    verify(limits.map { it.maxCompletionTokens } == listOf(10000, 1536, null, null))
    fun allowance(index: Int, edit: Boolean = false, window: Int = Context.DEFAULT_WINDOW) =
        Messages(emptyList(), orEndpoint.copy(model = limits[index].id), edit, window, model = limits[index]) { true }
    val thinking = allowance(0)
    verify(thinking.output == 8192 && thinking.expandOutput() && thinking.output == 10000 && !thinking.expandOutput())
    verify(allowance(1, true).let { it.output == 1536 && !it.expandOutput() })
    verify(allowance(2).output == 4096 && allowance(2, true).output == 8192)
    verify(allowance(0, true, 4096).let { it.output == 2048 && !it.expandOutput() })
    val codex = gpt.target(true).copy(model = "gpt-5.3-codex")
    val low = Messages(emptyList(), codex.copy(effort = Effort.LOW), true, Context.DEFAULT_WINDOW) { true }
    verify(low.output == 8192 && low.expandOutput() && low.output == 16384)
    val long = Messages(emptyList(), codex.copy(effort = Effort.HIGH), true, Context.DEFAULT_WINDOW) { true }
    verify(long.output == 16384)
    kotlinx.coroutines.runBlocking {
        val turns = long.plan("x".repeat(60000), listOf("F1 sample.java L1-L2\nclass Sample {}"), "rules")
        verify(long.output in 2048 until 16384 && !long.expandOutput() && "class Sample" in turns.last().content)
        verify(turns.sumOf { Context.units(it.content) + 8 } + long.output < Context.DEFAULT_WINDOW)
    }
    for (status in listOf(404, 405, 501))
        verify(Catalog.fallbackUri(orEndpoint, status).toString() == "https://openrouter.ai/api/v1/models")
    for (status in listOf(200, 401, 403, 429, 500, 503)) verify(Catalog.fallbackUri(orEndpoint, status) == null)
    verify(Catalog.fallbackUri(gpt.target(true), 404) == null)
    val refreshed = Catalog.parse("""{"data":[
        {"id":"openai/demo","is_open_weight":false},{"id":"~anthropic/demo","is_open_weight":false},
        {"id":"new/model","is_open_weight":true},{"id":"google/new"},{"id":"new/model:batch"}
    ]}""", Backend.OPENROUTER)
    verify(refreshed.map { it.id } == listOf("openai/demo", "~anthropic/demo", "new/model", "google/new"))
    val ds = Catalog.parse("""{"data":[{"id":"deepseek-flash","input_modalities":["text","image"],
        "context_window":1048576,"effort":{"supported_levels":["low","high","max"]}}]}""", Backend.DEEPSEEK).single()
    verify(ds.acceptsImages == true && ds.contextLength == 1048576 && ds.effortLevels == listOf(Effort.NONE, Effort.LOW, Effort.HIGH, Effort.MAX))
    verify(ds.parameters == setOf("tools"))
    val official = Catalog.openAIModels(listOf(
        ModelInfo("gpt-5.4-mini-2026-03-17"), ModelInfo("gpt-6.3-astra"), ModelInfo("new-model"),
        ModelInfo("gpt-4o", inputs = setOf("text"), parameters = emptySet())
    )).associateBy { it.id }
    verify(official.getValue("gpt-5.4-mini-2026-03-17").let { it.acceptsImages == true && it.parameters == setOf("tools", "reasoning", "structured_outputs") })
    verify(official.getValue("gpt-6.3-astra").let { it.acceptsImages == true && it.parameters == setOf("reasoning", "structured_outputs") })
    verify(official.getValue("new-model").let { it.inputs == null && it.parameters == null })
    verify(official.getValue("gpt-4o").let { it.acceptsImages == false && it.parameters?.isEmpty() == true })
    verify(Catalog.parse("""{"data":[{"id":"gpt-5.4-mini"}]}""", Backend.COMPATIBLE).single().inputs == null)
    for (bad in listOf("-1", "+3", "1e3", "NaN", "1.000000001", "1,90", "", " ")) {
        verify(PriceFields(bad, "1").rates() == null && PriceFields("1", bad).rates() == null)
    }
    verify(PriceFields("0", "2").rates() != null)
    fun call(s: String) = ToolCall.parse(JsonParser.parseString(s).asJsonObject)
    verify(call("""{"tool":"read_file","query":"a.py"}""") ==
        call("""{"query":"a.py","lines":100,"start":1,"tool":"read_file"}"""))
    verify(runCatching { call("""{"tool":"read_file","query":"a.py","start":0}""") }.isFailure)
    verify(runCatching { call("""{"tool":"search_code","query":"x","start":3}""") }.isFailure)
    verify(runCatching { call("""{"tool":"read_file","query":"a.py","lines":"3"}""") }.isFailure)
    verify(runCatching { call("""{"tool":"list_files","path":"src"}""") }.isFailure)
    fun fromModel(s: String) = ToolCall.fromModel(JsonParser.parseString(s).asJsonObject)
    verify(fromModel("""{"tool":"read_file","path":"src/task.py","start":"4","lines":"9"}""") ==
        ToolCall("read_file", "src/task.py", 4, 9))
    verify(fromModel("""{"tool":"list_files","path":"src"}""") == ToolCall("list_files", "src"))
    for (invalid in listOf(
        """{"tool":"read_file","path":"a","query":"b"}""",
        """{"tool":"read_file","path":"a","lines":"251"}""",
        """{"tool":"read_file","query":"a","start":"0"}""",
        """{"tool":"search_code","query":"a","path":"src"}""",
        """{"tool":"terminal","query":"a"}"""
    )) verify(runCatching { fromModel(invalid) }.exceptionOrNull() is ToolArgumentProblem)
    for ((tool, alias, q) in listOf(Triple("list_files", "directory", "src"),
        Triple("find_symbol", "identifier", "fee"), Triple("find_references", "identifier", "order"))) {
        val raw = """{"tool":"$tool","$alias":"$q"}"""
        verify(fromModel(raw) == ToolCall(tool, q))
        verify(runCatching { call(raw) }.isFailure)
        for (bad in listOf("""{"tool":"$tool","query":"$q","$alias":"$q"}""",
            """{"tool":"$tool","$alias":0}""", """{"tool":"$tool","$alias":null}""",
            """{"tool":"$tool","$alias":"$q","path":"$q"}"""))
            verify(runCatching { fromModel(bad) }.exceptionOrNull() is ToolArgumentProblem)
    }
    for (bad in listOf(
        """{"tool":"find_references","directory":"wrong"}""",
        """{"tool":"list_files","directory":"../tmp"}""",
        """{"tool":"read_file","path":"one/../a.py"}""",
        """{"tool":"read_file","query":"/Users/private.py"}""",
        """{"tool":"read_file","query":"C:\\private.py"}""",
        """{"tool":"read_file","query":"src//a.py"}""",
        """{"tool":"read_file","query":"src/a.py","start":200000,"lines":2}""",
        """{"tool":"search_code","identifier":"pay"}"""))
        verify(runCatching { fromModel(bad) }.exceptionOrNull() is ToolArgumentProblem)
    val sites = checkNotNull(CallSites.from("找出 invoice_total 的声明与所有调用位置"))
    verify(sites.symbol == "invoice_total")
    verify(CallSites.from("整理 invoice_total 的异常处理") == null)
    verify(CallSites.from("只看当前文件中 invoice_total 的所有调用行") == null)
    verify(CallSites.from("List all call sites of invoice_total within this file") == null)
    verify(CallSites.from("Find all callers of `submit`")?.symbol == "submit")
    val overloads = ScopedSymbol("Meter.amount")
    val java = "package foo;\nclass Meter { int amount() { return amount(0); } }"
    verify(overloads.pattern("foo/Meter.java", java, true)?.findAll(java)?.count() == 2)
    verify(overloads.pattern("foo/Other.java", java, true) == null)
    verify(CallSites.from("列出 `shop.pay.payToll` 的所有调用行")?.symbol == "shop.pay.payToll")
    verify(CallSites.from("列出 `ui.FareTest.java` 中的调用位置")?.anchor == ToolCall("search_files", "ui.FareTest.java"))
    verify(importedCallee("import data.costs as calc\ncalc.item_cost()") == "data.costs.item_cost")
    verify(importedCallee("import data.costs as calc\ncalc.item_cost()\ncalc.item_tax()") == null)
    verify(CallSites.from("列出 getValue 和 setValue 的调用位置")?.symbol == null)
    verify(CallSites.from("从 render 函数追踪所用方法的声明和所有调用行")?.anchor == ToolCall("find_symbol", "render"))
    verify(CallSites.from("Panel.kt 所用函数的定义和所有调用行")?.anchor == ToolCall("search_files", "Panel.kt"))
    verify(importedCallee("import a.label as render\nfun title() = render()") == "label")
    verify(importedCallee("from a import (\n    label as render,\n    name,\n)\nrender()") == "label")
    verify(importedCallee("from a import label, name\nlabel(name())") == null)
    verify(importedCallee("from a import label\nobj.label()") == null)
    val lookup = ToolCall("search_code", "getValue")
    val pair = CallSites.pair("getValue")
    verify(sites.expand(listOf(lookup), emptySet(), 5) == listOf(lookup) + pair)
    verify(sites.expand(listOf(lookup), setOf(pair.first()), 2) == listOf(lookup, pair.last()))
    verify(sites.expand(listOf(lookup), emptySet(), 1) == listOf(lookup))
    val source = LightVirtualFile("Lib.kt")
    val fn = Hit(source, "core/Lib.kt", 12)
    val otherFn = Hit(source, "old/Lib.kt", 4)
    val call = Hit(source, "show/Card.kt", 8, invocation = true)
    val locations = "`show/Card.kt:8`"
    val both = "列出 core 模块中 invoice_total 的声明和所有调用行，按路径和行号输出"
    fun complete(question: String, text: String, defs: List<Hit> = listOf(fn), partial: Boolean = false): String? {
        val lookupSites = CallSites.from(question) ?: return null
        val (decl, refs) = CallSites.pair("invoice_total")
        lookupSites.record(decl, defs, partial)
        lookupSites.record(refs, listOf(call), false)
        return lookupSites.completeDeclaration(text)
    }
    val full = "$locations\n`core/Lib.kt:12`"
    verify(complete(both, locations, listOf(fn, otherFn)) == full)
    verify(complete("找出 invoice_total 的定义及直接调用它的全部位置", locations) == full)
    verify(complete("List the definition and all call sites of `invoice_total`", locations) == full)
    verify(complete(both, full) == null)
    verify(complete(both, "引用见 $locations") == null)
    verify(complete(both, "`show/Card.kt:9`") == null)
    verify(complete(both, "$locations\n$locations") == null)
    verify(complete(both, locations, partial = true) == null)
    verify(complete(both, locations, listOf(otherFn)) == null)
    verify(complete(both, locations, listOf(fn, fn.copy(line = 18))) == null)
    verify(complete("列出 invoice_total 的定义及所有调用行", locations, listOf(fn, otherFn)) == null)
    verify(complete("列出 invoice_total 的所有调用行，排除定义", locations) == null)
    verify(complete("不要列出 invoice_total 的定义和所有调用行，只找入口", locations) == null)
    verify(complete("列出当前文件内 invoice_total 的声明和所有调用行", locations) == null)
    verify(complete("列出 invoice_total 的声明和所有调用行", locations, listOf(fn.copy(path = "odd`a`.kt"))) == null)
    val callersOnly = checkNotNull(CallSites.from("列出 invoice_total 的所有调用行，排除定义"))
    val (definitionQuery, usageQuery) = CallSites.pair("invoice_total")
    callersOnly.record(definitionQuery, listOf(fn), false)
    callersOnly.record(usageQuery, listOf(call), false)
    verify(!callersOnly.mismatch(listOf(call.location)))
    verify(callersOnly.mismatch(listOf(fn.location, call.location)))
    val r = RoundTrace(10, 100, 40, Usage(11, 5), true, mutableListOf(ToolTrace("search_code", 112, 3, true)))
    val metrics = TaskMetrics("completed", Effort.NONE, 1000, 125, 50, 1, 1, 0, 11, 5, null, listOf(r))
    verify(metrics.cacheFraction == null && metrics.cacheSavings == null)
    val mixed = metrics.copy(rounds = 2, inputTokens = 100, cost = "0.001".toBigDecimal(), traces = listOf(
        r.copy(usage = Usage(90, 1, 30), cacheSavings = "0.00003".toBigDecimal()),
        r.copy(usage = Usage(10, 4, 10), cacheSavings = "0.00001".toBigDecimal())))
    verify(mixed.cachedInput == 40L && mixed.cacheFraction == 0.4)
    verify(mixed.cacheSavings?.compareTo("0.00004".toBigDecimal()) == 0)
    verify(mixed.copy(traces = listOf(r, mixed.traces.last())).cachedInput == null)
    val traced = metrics.copy(prepareMs = 7, parseMs = 3, renderMs = 10, planWaitMs = 3,
        checks = listOf(CheckTrace(RunSite.COPY, CheckKind.GRADLE, CheckState.PASSED, 3, 10, 2, 0, 115)),
        traces = listOf(r.copy(repairs = mapOf(LocalRepair.DIRECTORY to 2, LocalRepair.NUMBER to 1))))
    verify(traced.localRepairCount == 3 && metrics.localRepairCount == 0)
    val steps = traced.stepLines()
    verify(steps.size == 3 && steps[0].contains("第 1 轮") && steps[1].contains("搜索代码"))
    verify(steps[2].contains("临时副本") && steps[2].contains("3 项测试"))
    val timing = traced.otlpJson(true)
    verify(listOf("prepare_ms", "parse_ms", "render_ms", "plan_wait_ms", "local_repairs").all { "codetwill.$it" in timing })
    verify("agent.check" in timing && "codetwill.tests" in timing && "codetwill.approval_ms" in timing)
    verify("codetwill.render_ms" !in metrics.otlpJson(false))
    val export = JsonParser.parseString(metrics.otlpJson(false)).asJsonObject["resourceSpans"].asJsonArray.single()
        .asJsonObject["scopeSpans"].asJsonArray.single().asJsonObject["spans"].asJsonArray.map { it.asJsonObject }
    verify(export.map { it["name"].asString } == listOf("agent.ask", "agent.round", "model.request", "tool.search_code"))
    verify(export.map { it["traceId"] }.distinct().single().asString.matches(Regex("[0-9a-f]{32}")))
    verify(export[1]["parentSpanId"] == export[0]["spanId"])
    verify(export.drop(2).all { it["parentSpanId"] == export[1]["spanId"] })
    verify(export[2]["startTimeUnixNano"].asJsonPrimitive.isString && export[2]["startTimeUnixNano"].asLong == 1010000000L)
}
