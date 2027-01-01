package sandbox

import com.google.gson.Gson
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationStarter
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import dev.luke.assistant.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.system.exitProcess

private data class Expected(val op: String, val path: String, val before: String?, val after: String?, val destination: String?)
private data class Past(val prompt: String, val answer: String)
private data class Task(val id: String, val group: String, val prompt: String, val mode: String,
                        val history: List<Past>?, val current: String?, val attachments: List<String>?, val sources: List<String>,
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

// Only write inside the temporary sandbox. Hidden tests and keys stay outside the project.
private fun export(result: TaskResult, candidate: Path): String {
    if (!result.complete) return "incomplete"
    val files = mutableMapOf<String, String?>()
    for (file in result.proposal?.files.orEmpty()) {
        if (file.op == Operation.DELETE || file.destination != file.path) files[file.path] = null
        if (file.op != Operation.DELETE) files[file.destination] = file.content(file.pending)
    }
    val gson = com.google.gson.GsonBuilder().serializeNulls().create()
    Files.writeString(candidate, gson.toJson(mapOf("files" to files, "answer" to result.text, "sources" to result.files)))
    return "pending_tests"
}

private data class Record(val id: String, val group: String, val trial: Int, val passed: Boolean,
                          val reason: String?, val metrics: TaskMetrics, val proof: Proof? = null)
// For paired trials only the previous decision is frozen. Requests, upgrades, grading and costs are live.
private data class Pick(val model: String, val effort: Effort, val window: Int)
private data class Previous(val first: Pick, val kind: String, val risk: Risk, val reason: String?,
                            val upgrades: Map<RoundIssue, Pick>) {
    fun route(base: Endpoint, pool: List<ModelInfo>, enable: Boolean): RouteDecision {
        fun target(p: Pick): RouteTarget {
            val model = pool.single { it.id == p.model }
            val e = base.copy(model = model.id, effort = p.effort)
            require(e.effort in e.chatEfforts(model) && p.window in 1..requireNotNull(model.contextLength))
            return RouteTarget(e, model, p.window, null)
        }
        return RouteDecision(target(first), kind, risk, reason,
            if (enable) upgrades.mapValues { target(it.value) } else emptyMap())
    }
}

private data class Baseline(val decisions: Map<String, Previous>)
private data class Run(val model: String, val effort: String, val strategy: String, val cases: MutableList<Record> = mutableListOf())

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
            val bases = System.getProperty("eval.models").split(",").map { model ->
                Config(chat = profile(model), enabled = false, configured = true, dataConsent = true)
            }
            val rates = System.getProperty("eval.input")?.let {
                TokenRates(it.toBigDecimal(), System.getProperty("eval.output").toBigDecimal(),
                    System.getProperty("eval.cached")?.toBigDecimal())
            }
            val currency = bases.first().target(true).currency
            val previous = System.getProperty("eval.previous", "0").toBigDecimal()
            val limit = System.getProperty("eval.budget")?.toBigDecimal()
            val budget = limit?.let { RequestBudget(it - previous, currency) }
            val skip = root.parent.resolve("skip.txt").let { if (Files.exists(it)) Files.readAllLines(it).toSet() else emptySet() }
            val gate = Semaphore(System.getProperty("eval.parallel", "1").toInt())
            val rounds = System.getProperty("eval.rounds").toInt()
            val repeats = System.getProperty("eval.repeat").toInt()
            val engineering = System.getProperty("eval.suite") == "engineering"
            val routing = System.getProperty("eval.suite") == "routing"
            val comparison = System.getProperty("eval.comparison") == "true"
            val evidenceFile = root.parent.resolve("evidence.json")
            val evidence = if (Files.exists(evidenceFile)) RouteEvidence.parse(Files.readString(evidenceFile)) else RouteEvidence.bundled
            val baseline = root.parent.resolve("previous.json").let {
                if (Files.exists(it)) gson.fromJson(Files.readString(it), Baseline::class.java) else null
            }
            val tasks = gson.fromJson(Files.readString(root.parent.resolve("tasks.json")), Array<Task>::class.java)
            val source = tasks.flatMap { it.sources }.distinct().associateWith { Files.readString(root.resolve(it)) }
            val data = mutableMapOf<String, Any?>(
                "backend" to provider, "mode" to if (provider == "scripted") "offline" else "live", "maxRounds" to rounds,
                "repeat" to repeats, "planned" to tasks.map { it.id }, "rates" to rates, "currency" to currency,
                "budget" to limit, "ide" to ApplicationInfo.getInstance().build.asString()
            )
            runBlocking {
                TrustedProjects.setProjectTrusted(root, true)
                val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(root, OpenProjectTask.build()))
                DumbService.getInstance(project).waitForSmartMode()
                val pool = if (!routing && !comparison && provider != "openrouter") emptyList() else if (provider == "scripted")
                    bases.map { ModelInfo(it.chat.model) }
                else {
                    val catalog = Catalog.list(bases.first().target(true), key)
                    bases.map { c -> catalog.single { it.id == c.chat.model } }
                }
                val matrix = root.parent.resolve("levels.json").let {
                    if (Files.exists(it)) com.google.gson.JsonParser.parseString(Files.readString(it)).asJsonObject else null
                }
                val configs = bases.flatMap { c ->
                    val info = pool.find { it.id == c.chat.model }
                    val levels = matrix?.getAsJsonArray(c.chat.model)?.map { it.asString }
                        ?: listOfNotNull(System.getProperty("eval.effort"))
                    if (matrix == null && levels.isEmpty()) listOf(c)
                    else levels.map { c.withEffort(Effort.valueOf(it.uppercase()), info = info) }
                }
                // All arms share the same service and consent. Each task owns its model, effort and trace.
                service<Settings>().loadState(bases.first())
                val fixed = if (comparison) configs.take(1) else configs
                val runs = System.getProperty("eval.strategies", "fixed").split(",").flatMap { strategy ->
                    if (strategy == "fixed") fixed.map { Run(it.chat.model, it.target(true).effort.name.lowercase(), strategy) }
                    else listOf(Run("auto-" + strategy, "auto", strategy))
                }
                data["runs"] = runs
                fun snapshot(models: List<ModelInfo>): List<Map<String, Any?>> {
                    val now = System.currentTimeMillis()
                    return models.map { m ->
                        val e = bases.first().target(true).copy(model = m.id)
                        val tariff = m.tariff ?: officialTariff(e)
                        mapOf("id" to m.id, "rates" to (rates ?: tariff?.rates(1024, now)),
                            "context" to m.contextLength, "outputLimit" to m.maxCompletionTokens,
                            "efforts" to m.effortLevels.ifEmpty { e.efforts }, "parameters" to m.parameters?.sorted(),
                            "inputs" to m.inputs?.sorted(), "specialty" to m.specialty)
                    }
                }
                if (routing || comparison) {
                    data["catalog"] = snapshot(pool)
                    data["base"] = if (provider == "scripted") "loopback" else configs.first().target(true).base
                    val frozen = root.parent.resolve("frozen-catalog.json")
                    if (Files.exists(frozen)) {
                        val expected = com.google.gson.JsonParser.parseString(Files.readString(frozen)).asJsonObject
                        if (expected.has("ide")) check(expected["ide"].asString == data["ide"])
                        check(expected["base"].asString == data["base"] && expected["catalog"] == gson.toJsonTree(data["catalog"])) {
                            "Catalog or price changed"
                        }
                    }
                }
                fun file(path: String) = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(
                    root.resolve(path).normalize().also { require(it.startsWith(root)) }))
                var halted: String? = null
                fun checkpoint() {
                    data["stopReason"] = budget?.stopped ?: halted
                    data["knownSpend"] = budget?.spent?.plus(previous)?.takeUnless {
                        budget.stopped == "cost_unknown" && it.signum() == 0
                    }
                    val tmp = Files.writeString(report.resolveSibling("partial.json"), gson.toJson(data))
                    Files.move(tmp, report, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }
                val paired = System.getProperty("eval.paired") == "true"
                val journal = report.resolveSibling("progress.jsonl")
                var completed = 0
                suspend fun attempt(i: Int, trial: Int, item: Task, tape: Tape? = null) {
                    if (budget?.stopped != null || halted != null) return
                    if ((routing || comparison) && provider == "openrouter") {
                        val fresh = try {
                            Catalog.list(bases.first().target(true), key)
                        } catch (_: ServiceProblem) {
                            halted = "catalog_unavailable"
                            return
                        }
                        val candidates = bases.mapNotNull { c -> fresh.find { it.id == c.chat.model } }
                        if (snapshot(candidates) != data["catalog"]) {
                            halted = "catalog_changed"
                            return
                        }
                    }
                    val run = runs[i]
                    val edit = when (item.mode) { "edit" -> true; "ask" -> false; else -> error("Invalid mode") }
                    val config = if (run.strategy == "fixed") configs.single {
                        it.chat.model == run.model && it.target(true).effort.name.lowercase() == run.effort
                    } else bases.first().withModel(AUTO_MODEL, edit)
                    val e = config.forMode(edit)
                    val history = item.history.orEmpty().map { Exchange(it.prompt, it.answer, e.base, e.model, emptyList(), edit, true) }
                    val refs = item.attachments.orEmpty().map { Attachment(file(it)) }
                    // A focused editor owns its Document. Keep the same invariant in the headless runner.
                    val current = item.current?.let(::file)
                    val document = current?.let { readAction { checkNotNull(FileDocumentManager.getInstance().getDocument(it)) } }
                    var task: AssistantTask? = null
                    val failure = try {
                        val choice = when (run.strategy) {
                            "delayed", "immediate", "keep" -> {
                                check(paired && tape != null && edit)
                                val timing = if (run.strategy == "keep") UpgradeTiming.NEVER
                                    else UpgradeTiming.valueOf(run.strategy.uppercase())
                                config.decide(RouteInput.from(edit, item.prompt, history, refs, current), pool,
                                    RoutePolicy.ADAPTIVE, evidence).copy(upgradeTiming = timing)
                            }
                            "before", "before_risk" -> checkNotNull(baseline).decisions.getValue(item.id)
                                .route(e, pool, run.strategy == "before").copy(upgradeTiming = UpgradeTiming.IMMEDIATE)
                            else -> {
                                val policy = if (run.strategy == "fixed") RoutePolicy.ADAPTIVE else RoutePolicy.valueOf(run.strategy.uppercase())
                                config.decide(RouteInput.from(edit, item.prompt, history, refs, current), pool, policy, evidence)
                            }
                        }
                        check(choice.endpoint.model != AUTO_MODEL)
                        val priced = if (rates == null) choice else choice.copy(first = choice.first.copy(rates = rates))
                        task = AssistantTask(project, priced.endpoint, edit, newSession = history.isEmpty(),
                            maxRounds = rounds, budget = budget, route = priced, keyProvider = { key })
                        task.replay = tape
                        val result = task.run(item.prompt, history, refs, current, {}, {})
                        val candidate = report.resolveSibling("candidate-$i-$trial-${item.id}.json")
                        if (routing) export(result, candidate) else grade(item, result, source, candidate.takeIf { engineering })
                    } catch (_: ServiceProblem) {
                        if (task == null) "route_unavailable" else "service_problem"
                    }
                    java.lang.ref.Reference.reachabilityFence(document)
                    val metrics = task?.metrics() ?: TaskMetrics("route_unavailable", e.effort, System.currentTimeMillis(),
                        0, null, 0, 0, 0, null, null, null, emptyList())
                    if ((routing || comparison) && metrics.rounds == 0 && budget?.stopped == null) halted = "preflight_error"
                    if (metrics.rounds != 0 || budget?.stopped == null) {
                        val record = Record(item.id, item.group, trial, failure == null, failure, metrics, tape?.proof())
                        run.cases += record
                        if (routing) Files.writeString(journal, gson.toJson(listOf(i, record)) + "\n",
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                        if (!routing || ++completed % 64 == 0) checkpoint()
                        if (tape == null || i != 0 || budget?.stopped != null) return
                        val first = tape.opportunity ?: return
                        // Keep and delayed are identical through the second verified failure.
                        val change = metrics.traces.indexOfFirst { it.upgrade != null }
                        if (change >= 0) attempt(2, trial, item, tape.fork(change))
                        attempt(1, trial, item, tape.fork(first))
                        if (trial <= repeats) {
                            for (branch in 1..2) attempt(0, trial + branch * repeats, item, tape.fork(first))
                        }
                    }
                }
                // Interleave the arms, offsetting tasks so concurrent requests do not share the same prefix by design.
                checkpoint()
                kotlinx.coroutines.coroutineScope {
                    if (paired) {
                        check(runs.map { it.strategy } == listOf("delayed", "immediate", "keep") && skip.isEmpty())
                        for (trial in 1..repeats) for (item in tasks)
                            launch { gate.withPermit { attempt(0, trial, item, Tape()) } }
                    } else for (trial in 1..repeats) for (pos in tasks.indices) for (step in runs.indices) {
                        val i = (step + pos + trial - 1) % runs.size
                        val item = tasks[(pos + if (routing || comparison) i * 5 else 0) % tasks.size]
                        if ("$i $trial ${item.id}" !in skip) launch { gate.withPermit { attempt(i, trial, item) } }
                    }
                }
                checkpoint()
            }
            exitProcess(0)
        } catch (ex: Throwable) {
            // Never persist request data, API keys or provider error messages.
            val location = generateSequence(ex) { it.cause }.take(4).joinToString(" / ") { failure ->
                val line = failure.stackTrace.firstOrNull { it.fileName == "Evaluation.kt" }?.lineNumber
                "${failure.javaClass.simpleName} @ Evaluation.kt:$line"
            }
            Files.writeString(report.resolveSibling("failure.txt"), location)
            exitProcess(1)
        }
    }
}
