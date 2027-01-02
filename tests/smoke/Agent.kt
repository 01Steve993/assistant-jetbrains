package sandbox

import com.intellij.openapi.project.Project
import com.intellij.openapi.components.service
import dev.luke.assistant.*
import java.io.File

suspend fun agentTest(project: Project, files: ProjectFiles, report: File) {
    fun task(edit: Boolean, limit: Int = 6) = AssistantTask(project, settings().target(true), edit,
        newSession = true, maxRounds = limit, rates = PriceFields("1", "2", "0.5").rates())
    suspend fun AssistantTask.ask(prompt: String) = run(prompt, emptyList(), emptyList(), null, {}, {})

    val saved = settings()
    val endpoint = saved.target(true)
    val past = List(9) { i ->
        Exchange("Keep rule $i", "old padding ".repeat(112), endpoint.base, endpoint.model, emptyList(), false, true)
    } + Exchange("Most recent", "Plan B", endpoint.base, endpoint.model, emptyList(), false, true)
    try {
        service<Settings>().loadState(saved.withWindow(endpoint, 4096))
        val first = task(false)
        val compressed = first.run("Check memory", past, emptyList(), null, {}, {})
        check(compressed.complete && compressed.compressed && compressed.rounds == 2)
        check(first.metrics().traces.size == 2 && first.metrics().cost != null)
        val reused = task(false).run("Check memory again", past, emptyList(), null, {}, {})
        check(reused.complete && reused.compressed && reused.rounds == 1)
        check(past.first().answer == "old padding ".repeat(112))
        val retry = task(false)
        val interrupted = runCatching {
            retry.run("Check memory", past.map { it.copy(prompt = "truncated-edit " + it.prompt) }, emptyList(), null, {}, {})
        }.exceptionOrNull()
        check(interrupted is ServiceProblem && retry.metrics().rounds == 1)
        val blocked = past + past.last().copy(files = listOf(".env")) + past.last()
        val filtered = task(false).run("Check history privacy", blocked, emptyList(), null, {}, {})
        check(filtered.complete && !filtered.compressed && filtered.rounds == 1)
        report.appendText("PASS incomplete summaries stop, excluded history blocks reuse of an older digest\n")
        val failure = task(false)
        val tooBig = runCatching { failure.ask("超长问题".repeat(2000)) }
        check(tooBig.exceptionOrNull() is ServiceProblem && failure.metrics().rounds == 0)
        report.appendText("PASS context summary, billed request, reuse, original history and oversized prompt guard\n")
    } finally {
        service<Settings>().loadState(saved)
    }

    val search = ProjectSearch(files)
    val labels = search.search("find_references", "label_for")
    check(labels.map { it.path to it.line } == listOf("app/labels.py" to 1, "app/labels.py" to 5)) { labels }
    check(search.search("find_references", "nextPage").any { it.path == "app/Other.kt" && it.line == 2 })
    check(search.search("search_code", "label_for").any { it.path == "data/labels.py" && it.line == 2 })
    report.appendText("PASS local Python and Kotlin import aliases, masked docs and unrelated names\n")
    val locations = task(false)
    val list = locations.ask("列出 label_for 的声明及所有调用行")
    val log = locations.metrics()
    check(list.complete && list.rounds == 2 && "app/labels.py:5" in list.text)
    check(log.traces.first().tools.map { it.name } == listOf("find_symbol", "find_references"))
    check(log.traces.first().issue == RoundIssue.CITATION && log.toolCalls == 2)
    for (origin in listOf("app/labels.py", "从 show 函数")) {
        val indirect = task(false)
        val answer = indirect.ask("$origin 查入口的目标函数定义和所有调用行")
        check(answer.complete && answer.rounds == 1 && indirect.metrics().toolCalls == 4)
    }
    val noEvidence = task(false)
    check(!noEvidence.ask("没有源码时查找所有调用位置").complete && noEvidence.metrics().outcome == "missing_source")
    check(noEvidence.metrics().rounds == 2)
    val exact = ProjectSearch(files, "列出 label_for 的声明及所有调用行")
    exact.execute(ToolCall("find_symbol", "label_for"))
    exact.execute(ToolCall("find_references", "label_for"))
    exact.execute(ToolCall("read_file", "data/labels.py"))
    val valid = "`data/labels.py:3` 和 `app/labels.py:5`"
    check(!exact.hasUnverifiedCitation(valid))
    check(exact.hasUnverifiedCitation("`data/labels.py:3`"))
    check(exact.hasUnverifiedCitation("$valid 和 `data/labels.py:2`"))
    check(exact.hasUnverifiedCitation("$valid 和 `app/labels.py:5`"))
    val locationList = ProjectSearch(files, "列出 label_for 的声明及所有调用行")
    val definitionRows = locationList.execute(ToolCall("find_symbol", "label_for"))
    val callerRows = locationList.execute(ToolCall("find_references", "label_for"))
    val completed = checkNotNull(locationList.sites?.completeDeclaration("`app/labels.py:5`"))
    check(completed == "`app/labels.py:5`\n`data/labels.py:3`")
    locationList.markDelivered(callerRows)
    check(locationList.hasUnverifiedCitation(completed))
    locationList.markDelivered(definitionRows)
    check(!locationList.hasUnverifiedCitation(completed))
    report.appendText("PASS missing declaration must survive context budgeting before inclusion\n")
    kotlinCitations(files, report)
    scopedLookups(files, report)
    ruleAndVersionChecks(files, report)
    val partialSearch = ProjectSearch(files, "列出 `notify` 的定义和所有调用行")
    partialSearch.execute(ToolCall("find_symbol", "notify"))
    check("Partial results" in partialSearch.execute(ToolCall("find_references", "notify")))
    check(!partialSearch.hasUnverifiedCitation("仅找到部分调用，如 `app/submit.py:2`"))
    val partialSites = task(false).ask("列出 `notify` 的所有调用行")
    check(partialSites.complete && partialSites.rounds == 2 && "app/submit.py:2" in partialSites.text)
    val repair = task(false)
    val fixedCalls = repair.ask("Repair two batches")
    check(fixedCalls.complete && fixedCalls.rounds == 5 && repair.metrics().toolCalls == 2)
    check(repair.metrics().traces.mapNotNull { it.issue } == List(2) { RoundIssue.TOOL_ARGUMENTS })
    report.appendText("PASS paired site lookup, duplicate and missing citations, partial results and bounded argument repair\n")
    val styled = task(true).ask("Mirror package style")
    check(styled.rounds == 2 && styled.proposal?.files?.single()?.path == "app/billing/profile.py")
    check("app/billing/order_profile.py" in styled.files && styled.reads == 1)
    val verified = task(false).ask("Verify first citation")
    check(verified.complete && verified.rounds == 3 && verified.text == "`app/second.py:1`")
    check(search.execute(ToolCall("search_files", "second.py")) == "app/second.py")
    check(search.hasUnverifiedCitation("`app/second.py:999`"))
    report.appendText("PASS automatic read-only peer style after discovery and first-turn citation verification\n")
    val source = checkNotNull(search.resolve("app/second.py"))
    val overlapping = ProjectSearch(files)
    overlapping.excerpt(source, 2, 2, 500)
    val outside = overlapping.excerpt(source, 1, 4, 500)
    check(" L1-L1" in outside && " L4-L4" in outside && " L1-L4" !in outside) { outside }
    check(overlapping.excerpt(source, 2, 1, 500).startsWith("已读取"))
    check(overlapping.read.values.single().ranges.size == 1)
    report.appendText("PASS overlapping reads send only missing ranges and keep the original file ID\n")
    val automatic = task(true)
    val fast = automatic.ask("Update one setting")
    check(fast.proposal?.files?.single()?.path == "app/second.py" && fast.rounds == 2)
    check(automatic.metrics().traces.first().tools.map { it.name }.toSet() == setOf("read_file", "search_code"))
    report.appendText("PASS targeted edit search supplies verified excerpts without another model round\n")
    val paired = task(true)
    val combined = paired.ask("Update both settings")
    val changed = checkNotNull(combined.proposal).files.single()
    check(combined.rounds == 2 && changed.content(changed.pending) == "a = 3\n# stable\n# unchanged\nb = 4\n")
    check(paired.metrics().traces.first().tools.size == 4)
    report.appendText("PASS two searches in one round can edit both targets with verified file IDs within the tool limit\n")
    val paths = search.execute(ToolCall("search_files", "users.py"))
    val hits = search.search("find_references", "nextPage")
    val declarations = search.execute(ToolCall("find_symbol", "nextPage"))
    val qa = task(false)
    val recovered = qa.ask("Recover search")
    val edit = task(true)
    val revised = edit.ask("Recover proposal")
    val invalid = task(true)
    val failed = invalid.ask("Bad proposal")
    val last = task(true, 1).ask("Bad proposal")
    val unsafe = task(true)
    val denied = runCatching { unsafe.ask("Refuse unsafe") }
    suspend fun batches() {
        val normalized = task(false)
        val normalizedResult = normalized.ask("Normalize batch aliases")
        check(normalizedResult.complete && normalizedResult.text == "Verified" && normalizedResult.rounds == 2)
        check(normalized.metrics().traces.first().repairs == mapOf(LocalRepair.DIRECTORY to 1, LocalRepair.IDENTIFIER to 2))
        check(normalized.metrics().traces.map { it.kind } == listOf(RequestKind.INITIAL, RequestKind.CONTEXT))
        for (cause in listOf("duplicate", "traversal", "excluded", "range")) {
            val rejected = task(false)
            val stopped = rejected.ask("Reject entire batch $cause")
            check(stopped.text == "Stopped" && rejected.metrics().toolCalls == 0 && stopped.rounds == 2) { cause }
            check(rejected.metrics().traces.last().kind == RequestKind.CORRECTION)
        }
        val codeOnlyReply = task(false)
        check(codeOnlyReply.ask("Code block only").text.startsWith("```python") && codeOnlyReply.metrics().toolCalls == 0)
        val envelope = task(true)
        check(envelope.ask("Strict proposal title").title == "检查生成配置" && envelope.metrics().rounds == 1)
        report.appendText("PASS deterministic alias normalization, strict non-execution of invalid batches and code examples\n")
    }
    batches()
    val fenced = task(true).ask("Fenced proposal")
    val citation = task(false).ask("Check citation")
    val billed = task(true)
    val empty = runCatching { billed.ask("No content billed") }

    check(paths == "data/users.py") { paths }
    check(hits.filter { it.path == "app/Calls.kt" }.map { it.line } == listOf(1, 3, 5))
    check("nextPageSize" !in declarations)
    check("nextPageSize" in search.execute(ToolCall("search_code", "nextPage")))
    check(search.search("find_symbol", "nextPag", partialSymbol = true).any { "nextPageSize" in it.excerpt })
    val miss = ProjectSearch(files)
    miss.execute(ToolCall("search_files", "no_such_module.py"))
    check(miss.hasUnverifiedCitation("`no_such_module.py:1`"))
    check(!miss.hasUnverifiedCitation("[service](https://example.org:443)"))
    check(citation.complete && citation.text == "`data/users.py:2`" && citation.rounds == 3)
    report.appendText("PASS file names have no invented line, exact references and checked source citation\n")
    check(recovered.complete && recovered.text == "`data/users.py:2`" && recovered.rounds == 3)
    check(qa.metrics().toolCalls == 1 && qa.metrics().traces.first().tools.isEmpty())
    check(qa.metrics().traces.first().issue == RoundIssue.TOOL_ARGUMENTS)
    check(qa.metrics().cost!!.compareTo("0.00039".toBigDecimal()) == 0)
    check(qa.metrics().cacheFraction == 0.2 && qa.metrics().cacheSavings!!.compareTo("0.00003".toBigDecimal()) == 0)
    val trace = qa.metrics().otlpJson(false)
    check("TOOL_ARGUMENTS" in trace && "not-to-be-executed" !in trace)
    check(revised.complete && revised.rounds == 3 && revised.title == "修改用户转换逻辑")
    check(revised.proposal?.files?.single()?.path == "data/users.py" && edit.metrics().toolCalls == 1)
    check(!failed.complete && failed.proposal == null && failed.rounds == 2 && "already edited" !in failed.text)
    check(!last.complete && last.rounds == 1 && "already edited" !in last.text)
    check(denied.exceptionOrNull() is ServiceProblem && unsafe.metrics().rounds == 1)
    check(unsafe.metrics().outcome == "invalid_proposal")
    check(fenced.complete && fenced.rounds == 1 && fenced.text == "No changes")
    report.appendText("PASS bounded tool and proposal correction, strict unsafe path refusal and valid fenced JSON\n")
    check(empty.exceptionOrNull() is ServiceProblem && billed.metrics().outcome == "request_error")
    check(billed.metrics().rounds == 1 && billed.metrics().inputTokens == 100L && billed.metrics().cost != null)
    report.appendText("PASS empty model response kept its usage without claiming success\n")
    val example = task(false).ask("Code example")
    check(example.complete && example.rounds == 2 && "fake.py:99" in example.text)
    val linked = task(false)
    check(!linked.ask("Bad link").complete && linked.metrics().outcome == "invalid_citation")
    check(linked.metrics().rounds == 3)
    val malformed = task(false).ask("Malformed search")
    check(malformed.text == "Which module?" && malformed.complete && malformed.rounds == 2)
    suspend fun checkReadOnlyProtocol() {
        val escaped = task(false)
        val previews = mutableListOf<String>()
        val correctedReply = escaped.run("Leaked control", emptyList(), emptyList(), null, {}, { previews += it.text })
        check(correctedReply.complete && correctedReply.text == "Recovered" && previews.none { it.startsWith("<") })
        check(escaped.metrics().traces.map { it.issue } == listOf(RoundIssue.TOOL_BATCH, null))
        check(escaped.metrics().toolCalls == 0)
        val repeatLeak = task(false)
        val rejected = repeatLeak.ask("Leaked control repeat")
        check(!rejected.complete && "<|open|>" !in rejected.text && repeatLeak.metrics().outcome == "invalid_tool")
        check(repeatLeak.metrics().rounds == 2 && repeatLeak.metrics().toolCalls == 0)
        check(task(false).ask("Literal control").text.contains("<|open|>tools<|sep|>"))
        report.appendText("PASS leaked tool markup never displayed or run, bounded retry and literal examples preserved\n")
        val numbered = ProjectSearch(files, "标明行号")
        val lines = numbered.execute(ToolCall("read_file", "data/users.py", 2, 2))
        check("L2-L3" in lines && "L2|    def load_user" in lines && "L3|        return str(user_id)" in lines)
        val raw = ProjectSearch(files).execute(ToolCall("read_file", "data/users.py", 2, 2))
        check("L2|" !in raw && "\n    def load_user" in raw)
        val one = "class UserRepository:"
        val tight = ProjectSearch(files, "逐行说明").excerpt(checkNotNull(search.resolve("data/users.py")), 1, 1, Context.units(one))
        check(tight.endsWith("\n$one"))
        check(numbered.hasUnverifiedCitation("参见 data/users.py:1"))
        check(numbered.hasUnverifiedCitation("参见 `data/users.py:2-4`"))
        check(numbered.hasUnverifiedCitation("`data/users.py#1`") && !numbered.hasUnverifiedCitation("`data/users.py#2-3`"))
        check(!numbered.hasUnverifiedCitation("说明见 data/users.py:2。"))
        check(numbered.hasUnverifiedCitation("参见 suspect/file.kt:5"))
        check(!numbered.hasUnverifiedCitation("http://example.org:8080"))
        check(!numbered.hasUnverifiedCitation("`data/users.py:2`") && numbered.hasUnverifiedCitation("`data/users.py:1`"))
        report.appendText("PASS explicit citation lines preserve offsets, edit text and inspected ranges\n")
    }
    checkReadOnlyProtocol()
    val mixed = task(true)
    check(runCatching { mixed.ask("Mixed actions") }.exceptionOrNull() is ServiceProblem)
    check(mixed.metrics().rounds == 1 && mixed.metrics().toolCalls == 0)
    val shared = task(true)
    check(!shared.ask("Shared correction").complete && shared.metrics().rounds == 2)
    check(shared.metrics().traces.map { it.issue } == listOf(RoundIssue.TOOL_BATCH, RoundIssue.EDIT_FORMAT))
    report.appendText("PASS citation checks skip examples, block invalid links and never loop on repeated invalid replies\n")

    val layered = task(true)
    val rescued = layered.ask("Repair batch then arguments")
    check(rescued.complete && rescued.proposal?.files?.single()?.path == "data/users.py")
    val rounds = layered.metrics().traces
    check(rounds.map { it.issue } == listOf(RoundIssue.TOOL_BATCH, RoundIssue.TOOL_ARGUMENTS, null, null))
    check(rounds.map { it.tools.size } == listOf(0, 0, 1, 0))
    check(layered.metrics().cost!!.compareTo("0.00052".toBigDecimal()) == 0)
    for ((prompt, limit, expected) in listOf(
        Triple("Repair batch then arguments repeat", 6, 3),
        Triple("Repair batch then arguments", 3, 2),
        Triple("Repeat invalid batch", 6, 2),
        Triple("Repeat invalid arguments", 6, 2)
    )) {
        val blocked = task(true, limit)
        check(!blocked.ask(prompt).complete)
        val log = blocked.metrics()
        check(log.rounds == expected && log.toolCalls == 0 && log.outcome == "invalid_tool")
    }
    report.appendText("PASS invalid batch then bad arguments can recover once without running rejected calls or exceeding limits\n")

    val anchor = task(true)
    val fixed = anchor.ask("Repair anchor")
    val file = checkNotNull(fixed.proposal).files.single()
    check(fixed.rounds == 3 && file.content(file.pending).startsWith("a = 3") && file.original.startsWith("a = 1"))
    check(anchor.metrics().traces[1].issue == RoundIssue.EDIT_ANCHOR)
    upgradeChecks(project, saved, task(false), report)
    val repeated = task(true)
    check(runCatching { repeated.ask("Repeat bad anchor") }.exceptionOrNull() is ServiceProblem)
    check(repeated.metrics().rounds == 3 && repeated.metrics().outcome == "invalid_proposal")
    val missing = task(true)
    val resolved = missing.ask("Missing source ID")
    check(resolved.rounds == 4 && resolved.proposal?.files?.single()?.path == "data/first.py")
    check(missing.metrics().traces[1].issue == RoundIssue.UNREAD_SOURCE)
    check(missing.metrics().traces[2].tools.single().name == "read_file")
    val targeted = task(true)
    val identified = targeted.ask("Missing source ID identify target")
    check(identified.rounds == 3 && identified.proposal?.files?.single()?.path == "data/first.py")
    check(targeted.metrics().traces.all { it.issue == null })
    val mixedUnsafe = task(true)
    check(runCatching { mixedUnsafe.ask("Missing source ID unsafe") }.exceptionOrNull() is ServiceProblem)
    check(mixedUnsafe.metrics().rounds == 2 && mixedUnsafe.metrics().traces.last().issue == RoundIssue.PROPOSAL_REJECTED)
    val java = task(true)
    val revisedJava = java.ask("Repair Java")
    val amount = checkNotNull(revisedJava.proposal).files.single()
    check(revisedJava.rounds == 3 && "return 2;" in amount.content(amount.pending)) {
        "Expected a Java type correction. rounds=${revisedJava.rounds}, issues=${java.metrics().traces.map { it.issue }}, " +
            "path=${amount.path}, size=${amount.original.length}, compiler=${javax.tools.ToolProvider.getSystemJavaCompiler()}, " +
            "replacement=${amount.pending.map { it.replacement }}"
    }
    check(java.metrics().traces[1].issue == RoundIssue.JAVA_DIAGNOSTIC)
    val dependency = task(true).ask("Repair Java dependency")
    check(dependency.rounds == 2 && dependency.proposal != null)
    val missingImport = task(true)
    val qualified = missingImport.ask("Repair Java import")
    val resolvedJava = checkNotNull(qualified.proposal).files.single()
    check(qualified.rounds == 3 && "java.util.Comparator" in resolvedJava.content(resolvedJava.pending))
    check(missingImport.metrics().traces[1].issue == RoundIssue.JAVA_DIAGNOSTIC)
    val missingPython = task(true)
    val python = missingPython.ask("Repair Python import")
    val resolvedPy = checkNotNull(python.proposal).files.single()
    check(python.rounds == 3 && resolvedPy.content(resolvedPy.pending).startsWith("from collections import Counter"))
    check(resolvedPy.original == "def count_items(rows):\n    pass\n")
    report.appendText("PASS missing JDK and Python sample imports trigger a checked proposal retry without writes\n")
    report.appendText("PASS missing IDs require a fresh read, unsafe mixed proposals stop, unresolved classpath is inconclusive\n")
    report.appendText("PASS exact anchor and Java diagnostics trigger a single clean proposal retry\n")

    val invalidEffort = AssistantTask(project, endpoint.copy(effort = Effort.NONE), true)
    check(runCatching { invalidEffort.ask("Unsupported effort") }.exceptionOrNull() is ServiceProblem && invalidEffort.metrics().rounds == 0)
    val noReasoning = endpoint.copy(model = "gpt-5.4-mini", effort = Effort.NONE)
    fun capped(budget: RequestBudget? = null) = AssistantTask(project, noReasoning, true,
        rates = PriceFields("1", "2", "0.5").rates(), budget = budget)
    for (suffix in listOf("blank", "partial")) {
        val retry = capped()
        val response = retry.ask("Grow output $suffix")
        check(response.complete && response.text == "Recovered" && response.rounds == 2)
        check(retry.metrics().traces.map { it.outputLimit } == listOf(8192, 16384))
        check(retry.metrics().traces.first().issue == RoundIssue.OUTPUT_LIMIT)
        check(retry.metrics().cost!!.compareTo("0.00026".toBigDecimal()) == 0)
    }
    val twice = capped()
    check(!twice.ask("Still too long").complete && twice.metrics().rounds == 2)
    val deniedRetry = capped(RequestBudget("0.03".toBigDecimal(), "USD"))
    check(runCatching { deniedRetry.ask("Grow output blank") }.exceptionOrNull() is ServiceProblem)
    check(deniedRetry.metrics().outcome == "budget_limit" && deniedRetry.metrics().rounds == 1)
    val visible = AssistantTask(project, noReasoning, false)
    val partial = visible.ask("Visible partial")
    check(!partial.complete && partial.text == "Already visible" && partial.rounds == 1)
    report.appendText("PASS one output expansion for hidden responses, both rounds billed, budget and visible text respected\n")
}

private suspend fun sparseUpgrade(project: Project, saved: Config, next: Endpoint, report: File) {
    val endpoint = saved.target(true)
    val samples = listOf(endpoint.model, next.model).mapIndexed { i, id ->
        mapOf("backend" to endpoint.backend.name.lowercase(), "base" to endpoint.base, "model" to id, "kind" to "fix",
            "effort" to "default", "passed" to 12, "stable" to (11 + i), "successes" to (35 + i), "count" to 12,
            "trials" to 3, "issues" to emptyMap<String, Int>(), "latencyMs" to 500,
            "usages" to List(36) { Usage(500, 80, 0) })
    }
    val measured = RouteEvidence.parse(com.google.gson.Gson().toJson(mapOf("version" to 1, "split" to "dev",
        "suite" to "sandbox", "profiles" to samples)))
    val picked = saved.withPrice(endpoint, PriceFields("1","2")).withPrice(next, PriceFields("3","6"))
        .withModel(AUTO_MODEL, true).decide(RouteInput(true, "修复支付回滚"),
            listOf(ModelInfo(endpoint.model), ModelInfo(next.model)), evidence = measured)
    check(picked.endpoint.model == endpoint.model)
    val sparse = AssistantTask(project, picked.endpoint, true, route = picked)
    check(sparse.run("Repeat bad anchor until switch", emptyList(), emptyList(), null, {}, {}).proposal != null)
    check(sparse.metrics().traces.mapNotNull { it.upgrade } == listOf(RoundIssue.EDIT_ANCHOR))
    report.appendText("PASS a verified anchor error with no prior occurrences routes once to the stronger same-service model\n")
}

private suspend fun kotlinCitations(files: ProjectFiles, report: File) {
    val search = ProjectSearch(files, "列出 tagFor 的声明和所有调用行")
    search.execute(ToolCall("find_symbol", "tagFor"))
    val found = search.execute(ToolCall("find_references", "tagFor"))
    check("app/Names.kt:3 " in found && "app/Names.kt:5 " in found) { found }
    search.execute(ToolCall("read_file", "app/Names.kt"))
    val first = "`data/Names.kt:2` 和 `app/Names.kt:3`"
    val all = "$first 和 `app/Names.kt:5`"
    check(!search.hasUnverifiedCitation(all))
    check(search.hasUnverifiedCitation(first))
    check(search.hasUnverifiedCitation("$all 和 `app/Names.kt:2`"))
    check(search.hasUnverifiedCitation("$all 和 `app/Names.kt:7`"))
    val results = ProjectSearch(files)
    results.execute(ToolCall("read_file", "data/Names.kt"))
    val packet = checkNotNull(CitedJson.packet("""{"reply":{"json":"[1]","sources":["data/Names.kt:2","data/Names.kt:1"]}}"""))
    val answer = checkNotNull(CitedJson.ARRAY.read(packet))
    check(!results.hasUnverifiedCitation(answer.references))
    val rendered = answer.render("tagFor(1) 的结果另附函数声明的行号", results::snapshot)
    check(rendered == "[1]\n`data/Names.kt:2`" && !results.hasUnverifiedCitation(rendered))
    check(results.hasUnverifiedCitation("${answer.references} `app/Names.kt:3`"))
    report.appendText("PASS Kotlin interpolation, aliases and exact citation validation\n")
}

private suspend fun correctionSteps(multi: AssistantTask, clarify: AssistantTask, report: File) {
    check(multi.run("Repair after search anchor", emptyList(), emptyList(), null, {}, {}).proposal != null)
    check(multi.metrics().traces.map { it.issue } == listOf(RoundIssue.TOOL_ARGUMENTS, null, RoundIssue.EDIT_ANCHOR, null))
    check(multi.metrics().traces.none { it.upgrade != null })
    val shown = mutableListOf<String>()
    val reply = clarify.run("Confirm schedule 只用一个问句向我确认", emptyList(), emptyList(), null, {}, { shown += it.text })
    check(reply.text == "早上还是晚上？" && reply.rounds == 2 && shown.none { "早上吗" in it })
    report.appendText("PASS corrected one question before display and kept the original model on a new error\n")
}

private suspend fun upgradeChecks(project: Project, saved: Config, clarify: AssistantTask, report: File) {
    val endpoint = saved.target(true)
    suspend fun AssistantTask.ask(prompt: String) = run(prompt, emptyList(), emptyList(), null, {}, {})
    val next = endpoint.copy(model = "another")
    val plan = RouteDecision(RouteTarget(endpoint, null, 16384, PriceFields("1","2").rates()), "fix", Risk.HIGH,
        "高风险 · 优先通过率和稳定性", mapOf(RoundIssue.EDIT_ANCHOR to
            RouteTarget(next, ModelInfo(next.model), 8192, PriceFields("4","8").rates())))
    fun routed(limit: Int = 6) = AssistantTask(project, endpoint, true, newSession = true, maxRounds = limit,
        rates = plan.first.rates, route = plan)
    val mixed = plan.copy(upgrades = upgradeIssues.associateWith { plan.upgrades.values.single() })
    fun different(limit: Int = 6, decision: RouteDecision = mixed) =
        AssistantTask(project, endpoint, true, maxRounds = limit, route = decision)
    correctionSteps(different(), clarify, report)
    val intervening = different()
    check(intervening.ask("Repair after search arguments").proposal != null)
    val brokenChain = intervening.metrics().traces
    check(brokenChain.map { it.issue } == listOf(RoundIssue.TOOL_ARGUMENTS, null, RoundIssue.TOOL_ARGUMENTS, null))
    check(brokenChain.all { it.model == endpoint.model && it.upgrade == null })
    report.appendText("PASS a successful search breaks a sequence of identical tool errors, no model switch\n")
    val changed = different(4)
    check(changed.ask("Mixed validation errors").proposal != null)
    val mixedTrace = changed.metrics().traces
    check(mixedTrace.map { it.issue } == listOf(RoundIssue.EDIT_FORMAT, RoundIssue.TOOL_ARGUMENTS, null, null))
    check(mixedTrace.map { it.model } == listOf(endpoint.model, endpoint.model, next.model, next.model))
    check(mixedTrace.mapNotNull { it.upgrade } == listOf(RoundIssue.TOOL_ARGUMENTS))
    for (limited in listOf(different(3), different(decision = plan), different(decision = mixed.copy(risk = Risk.MEDIUM)))) {
        check(!limited.ask("Mixed validation errors").complete)
        check(limited.metrics().rounds == 2 && limited.metrics().traces.none { it.upgrade != null })
    }
    val selfRepaired = routed()
    check(selfRepaired.ask("Repair anchor").proposal != null)
    check(selfRepaired.metrics().traces.all { it.model == endpoint.model && it.upgrade == null })
    val upgraded = routed()
    check(upgraded.ask("Repeat bad anchor until switch").proposal != null)
    val history = upgraded.metrics()
    check(history.routed && history.firstVisibleMs != null && history.cost != null)
    check(history.traces.map { it.model } == listOf(endpoint.model, endpoint.model, endpoint.model, "another"))
    check(history.traces.mapNotNull { it.upgrade } == listOf(RoundIssue.EDIT_ANCHOR))
    check(history.traces.last().charge?.amount == plan.upgrades.values.first().rates!!.estimate(history.traces.last().usage!!))
    val restored = com.google.gson.Gson().run { fromJson(toJson(history), TaskMetrics::class.java) }
    check(restored == history)
    sparseUpgrade(project, saved, next, report)
    val direct = AssistantTask(project, endpoint, true, route = plan.copy(upgradeTiming = UpgradeTiming.IMMEDIATE))
    check(direct.ask("Repair anchor").proposal != null)
    check(direct.metrics().traces.map { it.model } == listOf(endpoint.model, endpoint.model, "another"))
    val keep = AssistantTask(project, endpoint, true, route = plan.copy(upgradeTiming = UpgradeTiming.NEVER))
    check(runCatching { keep.ask("Repeat bad anchor") }.isFailure)
    check(keep.metrics().rounds == 4 && keep.metrics().traces.none { it.upgrade != null })
    val deniedTarget = plan.upgrades.values.single().copy(endpoint = next.copy(credentialId = "fill"))
    val foreign = plan.copy(upgrades = mapOf(RoundIssue.EDIT_ANCHOR to deniedTarget))
    val guarded = AssistantTask(project, endpoint, true, route = foreign)
    check(runCatching { guarded.ask("Repeat bad anchor until switch") }.isFailure)
    check(guarded.metrics().rounds == 3 && guarded.metrics().traces.none { it.upgrade != null })
    val limited = routed(3)
    check(runCatching { limited.ask("Repeat bad anchor") }.isFailure)
    check(limited.metrics().rounds == 3 && limited.metrics().traces.none { it.upgrade != null })
    val failedUpgrade = routed()
    check(runCatching { failedUpgrade.ask("Repeat bad anchor") }.isFailure)
    check(failedUpgrade.metrics().rounds == 4 && failedUpgrade.metrics().traces.count { it.upgrade != null } == 1)
    report.appendText("PASS self-repair before a single same-service upgrade, per-round billing and hard round cap\n")
}

private suspend fun scopedLookups(files: ProjectFiles, report: File) {
    val scopedSearch = ProjectSearch(files)
    check(scopedSearch.search("find_symbol", "shop.pay.payToll").map { it.location } == listOf("data/Toll.kt:2"))
    check(scopedSearch.search("find_references", "shop.pay.payToll").filter { it.invocation }.map { it.location } ==
        listOf("app/TollTest.kt:2"))
    check(scopedSearch.search("find_references", "data.costs.item_cost").filter { it.invocation }.map { it.location }.toSet() ==
        setOf("data/check_costs.py:3", "app/cost_tests.py:2"))
    val javaHits = scopedSearch.execute(ToolCall("find_references", "billing.Tariff.sumFare"))
    check("[method reference] app/FareTest.java:3 " in javaHits && "app/FareTest.java:4 " in javaHits) { javaHits }
    check(scopedSearch.search("find_references", "sumFare").filter { it.invocation }.map { it.location } == listOf("app/FareTest.java:4"))
    report.appendText("PASS disambiguated Kotlin packages and aliases, Python module aliases and relative import, Java method references\n")
}
