package sandbox

import com.google.gson.Gson
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationStarter
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.ex.ProjectManagerEx
import dev.luke.assistant.*
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.system.exitProcess

private data class Expected(val op: String, val path: String, val before: String?, val after: String?, val destination: String?)
private data class Task(val id: String, val group: String, val prompt: String, val sources: List<String>,
                        val citations: List<String>, val edits: List<Expected>)

private fun grade(task: Task, result: TaskResult, source: Map<String, String>, candidate: Path?): String? {
    if (!result.complete) return "incomplete"
    if (!result.files.containsAll(task.sources)) return "missing_source"
    if (task.citations.isNotEmpty()) {
        val citations = Regex("\u0060([^\u0060]+:[0-9]+)\u0060").findAll(result.text).map { it.groupValues[1] }.toList()
        return if (result.proposal == null && citations.sorted() == task.citations.sorted()) null else "wrong_citations"
    }
    val proposal = result.proposal ?: return "no_proposal"
    val grouped = task.edits.groupBy { it.path }
    if (proposal.files.map { it.path }.toSet() != grouped.keys) return "wrong_files"
    if (candidate != null) {
        if (proposal.files.any { it.op != Operation.MODIFY }) return "wrong_operation"
        val files = proposal.files.associate { it.path to it.content(it.pending) }
        Files.writeString(candidate, Gson().toJson(files))
        return "pending_tests"
    }
    for (file in proposal.files) {
        val edits = grouped.getValue(file.path)
        val first = edits.first()
        if (file.op.name.lowercase() != first.op || file.destination != (first.destination ?: file.path))
            return "wrong_operation"
        val content = file.content(file.pending)
        if (file.op == Operation.CREATE) {
            if (content.lines().filterNot(String::isBlank) != first.after!!.lines().filterNot(String::isBlank)) return "wrong_test"
        } else {
            var expected = source.getValue(file.path)
            for (edit in edits) if (edit.op == "modify") expected = expected.replace(edit.before!!, edit.after!!)
            if (content != expected) return "wrong_patch"
        }
    }
    return null
}

private fun profile(model: String): Profile {
    val provider = System.getProperty("eval.backend")
    val backend = when (provider) {
        "deepseek" -> Backend.DEEPSEEK
        "openai", "scripted" -> Backend.COMPATIBLE
        "ollama" -> Backend.OLLAMA
        "openrouter" -> Backend.OPENROUTER
        "bailian" -> Backend.BAILIAN
        else -> error("Unknown provider")
    }
    val workspace = System.getProperty("eval.workspace")
    val base = when {
        provider == "scripted" -> "http://127.0.0.1:" + System.getProperty("eval.port").toInt() + "/v1"
        backend == Backend.BAILIAN && workspace != null -> "https://$workspace.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"
        else -> backend.base
    }
    return Profile(backend, base, model)
}

// Lookup uses the same parser and endpoint restrictions as the plugin. No project or PasswordSafe access.
object ListModels {
    @JvmStatic fun main(args: Array<String>) {
        try {
            val endpoint = profile("").endpoint("chat")
            val key = System.getenv("CODETWILL_EVAL_KEY").orEmpty()
            val models = runBlocking { Catalog.list(endpoint, key) }
            val ids = models.map {
                val tariff = it.tariff ?: officialTariff(endpoint.copy(model = it.id))
                val rates = tariff?.rates(1024, System.currentTimeMillis())
                mapOf("id" to it.id, "currency" to tariff?.currency,
                    "input" to rates?.input?.stripTrailingZeros()?.toPlainString(),
                    "output" to rates?.output?.stripTrailingZeros()?.toPlainString())
            }
            println(Gson().toJson(ids))
            exitProcess(0)
        } catch (e: Exception) {
            System.err.println(problem(e))
            exitProcess(1)
        }
    }
}

private data class Record(val id: String, val group: String, val trial: Int, val passed: Boolean,
                          val reason: String?, val metrics: TaskMetrics)
private data class Run(val model: String, val effort: String, val cases: MutableList<Record> = mutableListOf())

class Evaluation : ApplicationStarter {
    override val requiredModality: Int get() = ApplicationStarter.NOT_IN_EDT
    override val isHeadless = true

    override fun main(args: List<String>) {
        val report = Path.of(System.getProperty("sandbox.report"))
        val gson = Gson()
        try {
            val root = report.parent.resolve("sample")
            check(root.parent == Path.of(System.getProperty("idea.config.path")).parent)
            val provider = System.getProperty("eval.backend")
            val key = if (provider in setOf("scripted", "ollama")) "" else checkNotNull(System.getenv("CODETWILL_EVAL_KEY"))
            val configs = System.getProperty("eval.models").split(",").map { model ->
                val c = Config(chat = profile(model), enabled = false, configured = true, dataConsent = true)
                System.getProperty("eval.effort")?.let { c.withEffort(Effort.valueOf(it.uppercase())) } ?: c
            }
            val rates = System.getProperty("eval.input")?.let {
                TokenRates(it.toBigDecimal(), System.getProperty("eval.output").toBigDecimal(),
                    System.getProperty("eval.cached")?.toBigDecimal())
            }
            val currency = configs.first().target(true).currency
            val budget = System.getProperty("eval.budget")?.let { RequestBudget(BigDecimal(it), currency) }
            val rounds = System.getProperty("eval.rounds").toInt()
            val repeats = System.getProperty("eval.repeat").toInt()
            val engineering = System.getProperty("eval.suite") == "engineering"
            val tasks = gson.fromJson(Files.readString(root.parent.resolve("tasks.json")), Array<Task>::class.java)
            val source = tasks.flatMap { it.sources }.distinct().associateWith { Files.readString(root.resolve(it)) }
            val runs = configs.map { Run(it.chat.model, it.target(true).effort.name.lowercase()) }
            val data = mutableMapOf<String, Any?>(
                "backend" to provider, "mode" to if (provider == "scripted") "offline" else "live", "maxRounds" to rounds,
                "repeat" to repeats, "planned" to tasks.map { it.id }, "rates" to rates, "currency" to currency,
                "budget" to budget?.limit, "ide" to ApplicationInfo.getInstance().build.asString(), "runs" to runs
            )
            runBlocking {
                TrustedProjects.setProjectTrusted(root, true)
                val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(root, OpenProjectTask.build()))
                DumbService.getInstance(project).waitForSmartMode()
                // Interleave models by task, with a fresh conversation and no applied changes each time.
                for (trial in 1..repeats) for (item in tasks) for ((i, config) in configs.withIndex()) {
                    if (budget?.stopped != null) return@runBlocking
                    service<Settings>().loadState(config)
                    val task = AssistantTask(project, config.target(true), item.edits.isNotEmpty(), newSession = true,
                        rates = rates, maxRounds = rounds, budget = budget, keyProvider = { key })
                    val failure = try {
                        val candidate = if (engineering) report.resolveSibling("candidate-$i-$trial-${item.id}.json") else null
                        grade(item, task.run(item.prompt, emptyList(), emptyList(), null, {}, {}), source, candidate)
                    } catch (_: ServiceProblem) {
                        "service_problem"
                    }
                    val metrics = task.metrics()
                    if (metrics.rounds != 0 || budget?.stopped == null) {
                        runs[i].cases += Record(item.id, item.group, trial, failure == null, failure, metrics)
                    }
                    data["stopReason"] = budget?.stopped
                    data["knownSpend"] = budget?.spent?.takeUnless { budget.stopped == "cost_unknown" && it.signum() == 0 }
                    val tmp = Files.writeString(report.resolveSibling("partial.json"), gson.toJson(data))
                    Files.move(tmp, report, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }
            }
            exitProcess(0)
        } catch (ex: Throwable) {
            System.err.println("Evaluation failed: " + ex.javaClass.simpleName)
            exitProcess(1)
        }
    }
}
