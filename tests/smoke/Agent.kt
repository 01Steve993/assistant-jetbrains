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
    val mixed = task(true)
    check(runCatching { mixed.ask("Mixed actions") }.exceptionOrNull() is ServiceProblem)
    check(mixed.metrics().rounds == 1 && mixed.metrics().toolCalls == 0)
    val shared = task(true)
    check(!shared.ask("Shared correction").complete && shared.metrics().rounds == 2)
    check(shared.metrics().traces.map { it.issue } == listOf(RoundIssue.TOOL_BATCH, RoundIssue.EDIT_FORMAT))
    report.appendText("PASS citation checks skip examples, block invalid links and never loop on repeated invalid replies\n")
}
