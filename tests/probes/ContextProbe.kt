package dev.luke.assistant

import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking

// Compile this same probe against each SDK distribution. No HTTP requests or project access.
fun main() = runBlocking {
    val api = Config().target(true)
    val exchanges = List(34) { index ->
        val request = if (index == 15) "已拒绝删除旧入口，禁止修改支付逻辑。" else "Check iteration $index"
        Exchange(request, "record $index ".repeat(210), api.base, api.model, emptyList(), false, true)
    }
    var summaries = 0
    val planner = Messages(exchanges, api, false, 4096) { true }
    val steps = (0 until 3).map { step ->
        val excerpts = List(step + 1) { i -> "F$i src/Part$i.kt L1-L2\nfun read$i() = $i" }
        val turns = planner.plan("Find related declarations", excerpts, "Read only") { _, _ ->
            summaries++
            "A short model summary."
        }
        val data = turns.joinToString("\n") { it.content }
        check(excerpts.last() in data && Context.units(data) + planner.output <= 4096)
        data
    }
    val previous = mutableSetOf<String>()
    val repeated = steps.sumOf { input ->
        input.lineSequence().filter(String::isNotEmpty).sumOf { line ->
            if (previous.add(line)) 0 else line.toByteArray().size
        }
    }
    val samples = listOf(
        """{"tool":"list_files","directory":"src"}""",
        """{"tool":"find_symbol","identifier":"load"}""",
        """{"tool":"find_references","identifier":"load"}""",
        """{"tool":"read_file","path":"src/Part0.kt","start":"2"}""",
        """{"tool":"read_file","path":"a","query":"b"}""",
        """{"tool":"find_references","identifier":2}""",
        """{"tool":"run_command","query":"skip"}"""
    )
    val accepted = samples.map { item ->
        try {
            ToolCall.fromModel(JsonParser.parseString(item).asJsonObject)
            true
        } catch (_: ServiceProblem) { false }
    }
    check(accepted.takeLast(3).none { it } && summaries <= 1)
    println(Gson().toJson(mapOf(
        "handled" to accepted, "summaryRequests" to summaries, "preservedConstraint" to steps.all { "禁止修改支付逻辑" in it },
        "bytes" to steps.sumOf { it.toByteArray().size }, "repeatedLineBytes" to repeated,
        "estimatedInput" to steps.sumOf(Context::units)
    )))
}
