package dev.luke.assistant

fun routingChecks(check: (Boolean) -> Unit) {
    calibratedRoutingChecks(check)
    for (issue in listOf(RoundIssue.TOOL_BATCH, RoundIssue.TOOL_ARGUMENTS)) {
        check(!canSummarize(6 - 4, issue))
        check(canSummarize(6 - 3, issue))
    }
    check(canSummarize(2, RoundIssue.EDIT_ANCHOR))
    check(canSummarize(2, null) && !canSummarize(1, null))
    val c = Config(chat = Profile(Backend.COMPATIBLE, "https://routing.test/v1", AUTO_MODEL))
    val models = listOf(ModelInfo("small", contextLength = 4096), ModelInfo("coder", contextLength = 16384))
    val provider = Config(chat = Profile(Backend.OPENROUTER, Backend.OPENROUTER.base, AUTO_MODEL))
    val levels = listOf(Effort.NONE, Effort.LOW, Effort.HIGH)
    val readerModel = ModelInfo("sample/reader", effortLevels = levels)
    fun readMode(question: String, model: ModelInfo = readerModel) =
        provider.decide(RouteInput(false, question, files = 1), listOf(model))
    for (question in listOf("分析闭包的捕获时机", "查找 emitEvent 的调用行", "run(4) 最后会返回什么？",
            "推演 normalize(-1) 的计算结果", "What does total(3, 7) print?", "What is the result of mapKey(null)?")) {
        val answer = readMode(question)
        check(answer.risk == Risk.MEDIUM && answer.endpoint.effort == Effort.LOW)
    }
    check(readMode("定位 emitEvent 的所有引用").endpoint.effort == Effort.HIGH)
    check(readMode("查找 emitEvent 的调用行", readerModel.copy(effortLevels = listOf(Effort.NONE, Effort.MINIMAL)))
        .endpoint.effort == Effort.MINIMAL)
    for (question in listOf("一句话解释 total() 的用途", "解释返回类型", "What does mapKey() mean?")) {
        val simple = readMode(question)
        check(simple.risk == Risk.LOW && simple.endpoint.effort == Effort.NONE)
    }
    check(readMode("分析闭包的捕获时机", readerModel.copy(effortLevels = listOf(Effort.NONE))).endpoint.effort == Effort.NONE)
    val manual = provider.withModel(readerModel.id, false).withEffort(Effort.NONE, info = readerModel)
    check(manual.decide(RouteInput(false, "分析闭包的捕获时机"), listOf(readerModel)).endpoint.effort == Effort.NONE)
    val task = RouteInput(true, "修改登录验证", files = 1)
    val plan = c.decide(task, models)
    check(plan.risk == Risk.HIGH && plan.kind == "fix" && plan.upgrades.isEmpty())
    check(c.decide(RouteInput(false, "解释这条日志\n" + "x".repeat(3500)), models).risk == Risk.LOW)
    check(c.decide(RouteInput(false, "找出所有引用"), models).kind == "retrieval")
    check(c.decide(RouteInput(true, "按同包风格增加测试"), models).kind == "style")
    check(c.decide(RouteInput(true, "把接口改成异步"), models).risk == Risk.HIGH)
    check(c.decide(task.copy(attachmentUnits = 3600), models).endpoint.model == "coder")
    check(c.decide(task, models.reversed()).endpoint == plan.endpoint)
    check(c.decide(task, models, RoutePolicy.LEGACY).endpoint == c.route(true, task.prompt, 1, false, models))
    val fixed = c.withModel("custom", true)
    check(fixed.decide(task, emptyList()).endpoint == fixed.forMode(true))
    check(runCatching { c.decide(task.copy(images = 1), models) }.exceptionOrNull() is ServiceProblem)
    check(runCatching { c.decide(task.copy(attachmentUnits = 32000), models) }.exceptionOrNull() is ServiceProblem)
    check(c.decide(RouteInput(false, "列出目标函数的定义和所有实际调用行"), models).kind == "retrieval")
    check(c.decide(RouteInput(true, "将序列化方法抽取到新文件，更新入口"), models).let {
        it.kind == "refactor" && it.risk == Risk.HIGH
    })
    check(c.decide(RouteInput(true, "防止金额计算溢出"), models).risk == Risk.HIGH)
    check(c.decide(RouteInput(true, "修复计数器回绕"), models).risk == Risk.HIGH)
    check(c.decide(RouteInput(true, "库存不足要回滚"), models).risk == Risk.HIGH)
    check(c.decide(RouteInput(false, "找出所有重载的调用方以及转发委托"), models).risk == Risk.HIGH)
    check(c.decide(RouteInput(true, "还是有问题，空输入会越界"), models).kind == "recovery")
    check(c.decide(RouteInput(true, "按同包写法实现单个文本格式化方法", files = 1), models).risk == Risk.LOW)
    check(c.decide(RouteInput(true, "按照同包风格修复订单重复扣款", files = 1), models).risk == Risk.HIGH)
    for (prompt in listOf("把计算器的源文件挪到 common/ 并改掉导入", "Move the file into the shared package",
            "移除旧实现 src/legacy/Parser.kt，改用公共解析器")) {
        check(c.decide(RouteInput(true, prompt), models).let { it.kind == "refactor" && it.risk == Risk.HIGH })
    }
    check(c.decide(RouteInput(true, "移除多余的空白字符"), models).kind == "fix")
    check(c.decide(RouteInput(false, "先向我确认未约定的行为，调用方没有规定默认值"), models).let {
        it.kind == "recovery" && it.risk == Risk.LOW
    })
    check(c.decide(RouteInput(false, "确认所有调用方的位置"), models).kind == "retrieval")
    check(c.decide(RouteInput(false, "定位所有间接调用，不确定先问我"), models).risk == Risk.HIGH)
    check(c.decide(RouteInput(true, "把重复名字先统一成大写再去重", files = 1), models).risk == Risk.HIGH)
    check(c.decide(RouteInput(false, "递归改写会影响哪些调用方？"), models).risk == Risk.HIGH)
    check(c.decide(RouteInput(false, "讲解 Unicode 码点和代理对"), models).risk == Risk.LOW)
    for (prompt in listOf("修复字符串截断，按字素簇保留首尾", "避免闰年最后一天越界",
            "Merge overlapping intervals", "按同包约定将记录按地区分组后去重")) {
        check(c.decide(RouteInput(true, prompt, files = 1), models).risk == Risk.HIGH)
    }
    check(c.decide(RouteInput(true, "按同包规则去重，保持顺序", files = 1), models).risk == Risk.MEDIUM)
    check(c.decide(RouteInput(false, "分析闭包对变量的捕获时机"), models).risk == Risk.MEDIUM)
    for (request in listOf("将 parse(text) 替换为 decode(text, flags)，更新入口并移除旧接口",
            "增加接口参数，所有调用处要同步调整", "Change the method signature and update its callers",
            "Replace readSize with measureSize(width, height) and remove the old API",
            "仍然需要把 fetch 迁移到统一服务，适配调用方")) {
        check(c.decide(RouteInput(true, request), models).let { it.kind == "refactor" && it.risk == Risk.HIGH })
    }
    for (request in listOf("替换文件里的空格为制表符", "修复字符串解析，保留签名", "Replace blank values with defaults")) {
        check(c.decide(RouteInput(true, request), models).kind == "fix")
    }
    check(c.decide(RouteInput(false, "解释为什么需要改变接口签名"), models).kind == "qa")
    check(c.decide(RouteInput(false, "追踪局部导入中的所有调用点"), models).risk == Risk.HIGH)
    check(c.decide(RouteInput(false, "查找 helper 的调用点"), models).risk == Risk.MEDIUM)
    for (request in listOf("返回前 5 条，分数降序，同分时按 ID 升序", "按出现顺序去重后截取前 N 个",
            "解析数字时丢弃非法值和范围以外的记录", "避免修改原数组，分数相同时保持原顺序")) {
        check(c.decide(RouteInput(true, request, files = 1), models).risk == Risk.HIGH)
    }
    val followup = RouteInput.from(true, "上次改动还没生效", listOf(
        Exchange("处理并发写入", "OK", c.chat.address, "alpha", emptyList(), true, true)), emptyList(), null)
    check(c.decide(followup, models).risk == Risk.HIGH)
    for (request in listOf(
            "用 lookup(key, fallback) 接替 getKey，首页和导出都要改用新入口，旧方法下线",
            "给 price 增加 priceFor，原 API 保持可用并转调新实现",
            "旧函数留作兼容层，委托给 compute，新代码直接调用 compute",
            "Replace readTag with readLabel and switch both callers to the new function",
            "Keep the old API as a wrapper that delegates to totalFor")) {
        val change = c.decide(RouteInput(true, request, files = 1), models)
        check(change.kind == "refactor" && change.risk == Risk.HIGH)
    }
    for (request in listOf("修复空值，保留原 API 和行为", "把两个按钮都改用新颜色", "修复委托属性的空指针",
            "Use the existing API to display both prices", "让原方法直接返回零")) {
        check(c.decide(RouteInput(true, request), models).kind == "fix")
    }
    check(c.decide(RouteInput(false, "解释旧接口如何委托给新接口"), models).kind == "qa")
    for (request in listOf("接口参数顺序需要互换，保留输出", "对调 parse 的前两个形参，同步转换",
            "函数的入参次序改成先日期后时区", "Swap the first two parameters of decode", "Reorder the arguments of send")) {
        val decision = c.decide(RouteInput(true, request), models)
        check(decision.kind == "refactor" && decision.risk == Risk.HIGH)
    }
    for (request in listOf("修复参数顺序检查时的空指针", "交换显示顺序", "Keep the argument order intact")) {
        check(c.decide(RouteInput(true, request), models).kind == "fix")
    }
    check(c.decide(RouteInput(false, "解释接口参数顺序怎么换"), models).kind == "qa")
    for (prompt in listOf(
            "抽取 cardMark 和 wireMark 共有的位奇偶计算到文件 data/MeshParity.kt 中的 meshParity(x)，两处都用它",
            "将 buildInvoiceRows 和 buildQuoteRows 重复的金额展示逻辑抽取成公共函数 formatMoney",
            "Extract the shared counter logic from totalPending and totalQueued into a new module")) {
        val choice = c.decide(RouteInput(true, prompt), models)
        check(choice.kind == "refactor" && choice.risk == Risk.HIGH)
        check(c.decide(RouteInput(false, prompt), models).kind == "qa")
    }
    for (prompt in listOf("从输入字符串中抽取用户编号，不要改变数据结构。结果写到已有文件",
            "提取所有参数并按值排序，保留文件名字段", "Extract the numeric part of a multipart filename")) {
        check(c.decide(RouteInput(true, prompt), models).kind == "fix")
    }
    val pool = listOf(ModelInfo("alpha"), ModelInfo("beta"))
    val priced = c.withPrice(c.target(true).copy(model = "alpha"), PriceFields("2","4"))
        .withPrice(c.target(true).copy(model = "beta"), PriceFields("1","2"))
    fun stats(id: String, passed: Int, stable: Int, faults: Int): String {
        val usage = List(36) { """{"input":500,"output":80}""" }.joinToString(",")
        return """{"backend":"compatible","base":"https://routing.test/v1","model":"$id","kind":"fix",
            "effort":"default","passed":$passed,"stable":$stable,"count":12,"successes":${passed*2+stable},
            "latencyMs":500,"trials":3,"issues":{"EDIT_ANCHOR":$faults},"usages":[$usage]}"""
    }
    val json = """{"version":1,"split":"dev","suite":"fixture","profiles":[${stats("alpha",12,12,3)},${stats("beta",11,10,1)}]}"""
    val evidence = RouteEvidence.parse(json)
    val auto = priced.decide(task, pool, evidence = evidence)
    check(auto.endpoint.model == "alpha" && auto.upgrades[RoundIssue.EDIT_ANCHOR]?.endpoint?.model == "beta")
    val firstOnly = priced.decide(task, pool, RoutePolicy.RISK, evidence)
    check(firstOnly.endpoint == auto.endpoint && firstOnly.upgrades.isEmpty())
    check(priced.decide(task, pool.reversed(), evidence = evidence) == auto)
    // A newly observed protocol error is actionable if an independent candidate did better on the task.
    val sparse = RouteEvidence.parse("""{"version":1,"split":"dev","suite":"sparse","profiles":[
        ${stats("alpha",12,12,0)},${stats("beta",12,11,0)}]}""")
    val firstError = priced.decide(task, pool, evidence = sparse)
    check(firstError.endpoint.model == "beta" && firstError.upgrades[RoundIssue.TOOL_ARGUMENTS]?.endpoint?.model == "alpha")
    check(firstError.upgrades.keys.all { it in upgradeIssues })
    check(priced.decide(task, pool, RoutePolicy.RISK, sparse).upgrades.isEmpty())
    check(priced.decide(task.copy(prompt = "更新说明"), pool, evidence = sparse).upgrades.isEmpty())
    val near = priced.withPrice(c.target(true).copy(model = "alpha"), PriceFields("1.06","2.12"))
    check(near.decide(task, pool, evidence = sparse).endpoint.model == "alpha")
    check(near.decide(task.copy(prompt = "常规修复"), pool, evidence = sparse).endpoint.model == "beta")
    val weak = RouteEvidence.parse("""{"version":1,"split":"dev","suite":"weak","profiles":[
        ${stats("alpha",12,12,6)},${stats("beta",11,7,0)}]}""")
    check(priced.decide(task, pool, evidence = weak).upgrades.isEmpty())
    val expensive = priced.withPrice(c.target(true).copy(model = "alpha"), PriceFields("100","200"))
    check(expensive.decide(task, pool, evidence = sparse).upgrades.isEmpty())
    check(priced.decide(task.copy(prompt = "更新注释"), pool, evidence = evidence).endpoint.model == "beta")
    check(priced.decide(task.copy(prompt = "修复排序"), pool, evidence = evidence).endpoint.model == "beta")
    check(c.decide(task, pool, evidence = evidence).upgrades.isEmpty())
    check(priced.decide(task, pool.take(1), evidence = evidence).upgrades.isEmpty())
    check(priced.decide(task, pool.map { ModelInfo(it.id + "-2") }, evidence = evidence).upgrades.isEmpty())
    check(priced.decide(task, pool, evidence = RouteEvidence.parse(json.replace("routing.test","another.test"))).upgrades.isEmpty())
    check(runCatching { RouteEvidence.parse(json.replace("dev", "holdout")) }.isFailure)
    check(runCatching { RouteEvidence.parse(json.replace("\"count\":12", "\"count\":11")) }.isFailure)
    check(runCatching { c.decide(task, emptyList()) }.exceptionOrNull() is ServiceProblem)
    check(c.decide(task.copy(images = 1), pool + ModelInfo("vision", inputs = setOf("text", "image"))).endpoint.model == "vision")
    check(c.decide(task, pool + ModelInfo("speech", inputs = setOf("audio"))).excluded == mapOf("endpoint" to 1))
    check(c.decide(task.copy(historyUnits = 2048), models).endpoint.model == "coder")
}
