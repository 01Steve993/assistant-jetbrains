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
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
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

private fun features(e: Endpoint, m: ModelInfo, rates: TokenRates?, canonical: Boolean = true): Map<String, Any?> {
    val tariff = m.tariff ?: officialTariff(e)
    // The service can return the same supported levels in a different order on successive GETs.
    // Normalize the snapshot only, keeping the policy and historical calibration format untouched.
    val levels = if (e.officialOpenAI || e.backend == Backend.DEEPSEEK) e.chatEfforts(m)
        else m.effortLevels.ifEmpty { e.efforts }
    return mapOf("id" to m.id, "rates" to (rates ?: tariff?.rates(1024, System.currentTimeMillis())),
        "context" to m.contextLength, "outputLimit" to m.maxCompletionTokens,
        "efforts" to if (canonical) levels.sortedBy { it.name } else levels, "parameters" to m.parameters?.sorted(),
        "inputs" to m.inputs?.sorted(), "specialty" to m.specialty,
        "publicCatalog" to m.publicCatalog.takeIf { it })
}

// Observe dispatch after context budgeting. Replayed prefixes make no reservation and incur no new charge.
private class Observation(private val lines: Map<String, List<String>>, attest: Boolean) {
    val requests = if (attest) mutableListOf<String>() else null
    val seen = mutableSetOf<String>()

    var reservations = 0
    var settlements = 0

    fun observe(payload: Any?) {
        if (payload !is List<*>) {
            settlements++
            return
        }
        reservations++
        requests?.add(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(Gson().toJson(payload).toByteArray())))
        if (lines.isEmpty()) return
        val input = (payload.last() as Turn).content.lines()
        for ((index, text) in input.withIndex()) {
            val hit = found.find(text)
            if (hit != null) {
                val (path, row, content) = hit.destructured
                if (content.isNotBlank() && lines[path]?.getOrNull(row.toInt() - 1)?.trim() == content.trim())
                    seen.add("$path:$row")
            }
            val (path, from, to) = (header.find(text) ?: continue).destructured
            val source = lines[path] ?: continue
            val first = from.toInt()
            for (row in first..minOf(source.size, to.toInt())) {
                val raw = input.getOrNull(index + 1 + row - first)?.removePrefix("L$row|") ?: break
                if (row > 0 && raw.isNotBlank() && raw.trim() == source[row - 1].trim()) seen.add("$path:$row")
            }
        }
    }

    companion object {
        private val header = Regex("""F\d+ ([\w./-]+) L(\d{1,6})-L(\d{1,6})""")
        private val found = Regex("""([\w./-]+):(\d{1,6}) (.+)""")
    }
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
                mapOf("id" to it.id, "currency" to tariff?.currency, "base" to endpoint.base,
                    "features" to features(endpoint.copy(model = it.id), it, null),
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
private fun export(result: TaskResult, candidate: Path, observation: Observation?): String {
    if (!result.complete) return "incomplete"
    val files = mutableMapOf<String, String?>()
    for (file in result.proposal?.files.orEmpty()) {
        if (file.op == Operation.DELETE || file.destination != file.path) files[file.path] = null
        if (file.op != Operation.DELETE) files[file.destination] = file.content(file.pending)
    }
    val gson = com.google.gson.GsonBuilder().serializeNulls().create()
    Files.writeString(candidate, gson.toJson(mapOf("files" to files, "answer" to result.text, "sources" to result.files,
        "locations" to observation?.seen)))
    return "pending_tests"
}

private data class Record(val id: String, val group: String, val trial: Int, val passed: Boolean,
                          val reason: String?, val metrics: TaskMetrics, val proof: Proof? = null,
                          val requestDigests: List<String>? = null)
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
            val comparison = System.getProperty("eval.comparison") == "true"
            val acceptance = System.getProperty("eval.acceptance") == "true"
            val limit = System.getProperty("eval.budget")?.toBigDecimal()
                ?: if (comparison && provider == "scripted") 100.toBigDecimal() else null
            val budget = limit?.let { RequestBudget(it - previous, currency) }
            val skip = root.parent.resolve("skip.txt").let { if (Files.exists(it)) Files.readAllLines(it).toSet() else emptySet() }
            val gate = Semaphore(System.getProperty("eval.parallel", "1").toInt())
            val rounds = System.getProperty("eval.rounds").toInt()
            val repeats = System.getProperty("eval.repeat").toInt()
            val engineering = System.getProperty("eval.suite") == "engineering"
            val routing = System.getProperty("eval.suite") == "routing"
            val offset = System.getProperty("eval.trial", "1").toInt() - 1
            val lines = root.parent.resolve("source-list.txt").let { file ->
                if (!comparison || !routing) emptyMap()
                else Files.readAllLines(file).associateWith { path ->
                    Files.readAllLines(root.resolve(path).normalize().also { require(it.startsWith(root)) })
                }
            }
            val evidenceFile = root.parent.resolve("evidence.json")
            // An explicit matrix overrides provisional backups. Let the plugin load its own evidence just as the sidebar does.
            val evidence = if (Files.exists(evidenceFile)) RouteEvidence.parse(Files.readString(evidenceFile)) else null
            if (acceptance) check(evidence == null)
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
                    val catalog = Catalog.list(bases.first().target(true), key, refresh = comparison)
                    bases.map { c -> catalog.single { it.id == c.chat.model } }
                }
                val matrix = root.parent.resolve("levels.json").let {
                    if (Files.exists(it)) com.google.gson.JsonParser.parseString(Files.readString(it)).asJsonObject else null
                }
                val configs = (if (acceptance) bases.take(1) else bases).flatMap { c ->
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
                if (acceptance) {
                    check(comparison && routing && rounds == 6 && repeats == 1 && tasks.size == 72 && skip.isEmpty())
                    check(runs.map { it.strategy } == listOf("fixed", "adaptive", "keep"))
                    check(pool.none { it.publicCatalog })
                }
                data["runs"] = runs
                fun snapshot(models: List<ModelInfo>) = models.map { m ->
                    features(bases.first().target(true).copy(model = m.id), m, rates, comparison)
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
                val halted = java.util.concurrent.atomic.AtomicReference<String?>()
                fun halt(reason: String) {
                    // The sink runs inside the same budget monitor as reserve and record.
                    synchronized(budget ?: halted) { halted.compareAndSet(null, reason) }
                }
                fun stopped() = budget?.stopped ?: halted.get()
                val active = ThreadLocal<Observation>()
                if (comparison) {
                    val sink = java.util.function.Consumer<Any?> { value ->
                        if (value is List<*>) {
                            // Direct DeepSeek tariffs can change between the catalog refresh and the next turn.
                            if (acceptance && provider == "deepseek" && snapshot(pool) != data["catalog"]) halt("catalog_changed")
                            if (halted.get() != null) throw ServiceProblem("对照已停止。")
                        }
                        val source = if (acceptance && provider in listOf("openai", "deepseek")) "reference" else "reported"
                        if (provider != "scripted" && value is Charge && value.source != source) halt("cost_unknown")
                        checkNotNull(active.get()).observe(value)
                    }
                    RequestBudget::class.java.getField("evalSink").set(checkNotNull(budget), sink)
                }
                fun checkpoint() {
                    data["stopReason"] = stopped()
                    data["knownSpend"] = budget?.spent?.plus(previous)?.takeUnless {
                        budget.stopped == "cost_unknown" && it.signum() == 0
                    }
                    val tmp = Files.writeString(report.resolveSibling("partial.json"), gson.toJson(data))
                    Files.move(tmp, report, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }
                val paired = System.getProperty("eval.paired") == "true"
                val journal = report.resolveSibling("progress.jsonl")
                var completed = 0
                val catalogGate = Mutex()
                var started = 0
                var checkedAt = System.nanoTime()
                suspend fun eligible(): Boolean = catalogGate.withLock {
                    if (stopped() != null) return@withLock false
                    if ((!routing && !comparison) || provider !in listOf("openrouter", "openai", "deepseek")) return@withLock true
                    // One fresh snapshot per block, then recheck after 32 starts or two minutes.
                    if (comparison && started++ < 32 && System.nanoTime() - checkedAt < 120_000_000_000L)
                        return@withLock true
                    val fresh = try {
                        Catalog.list(bases.first().target(true), key, refresh = comparison)
                    } catch (_: ServiceProblem) {
                        halt("catalog_unavailable")
                        return@withLock false
                    }
                    started = 1
                    checkedAt = System.nanoTime()
                    val candidates = bases.mapNotNull { c -> fresh.find { it.id == c.chat.model } }
                    if (snapshot(candidates) != data["catalog"]) halt("catalog_changed")
                    stopped() == null
                }
                suspend fun attempt(i: Int, trial: Int, item: Task, tape: Tape? = null) {
                    if (!eligible()) return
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
                    val observation = if (comparison) Observation(if (edit) emptyMap() else lines, acceptance) else null
                    val failure = try {
                        val choice = when (run.strategy) {
                            "delayed", "immediate", "keep" -> {
                                check(tape != null && (paired && edit || acceptance && run.strategy == "keep"))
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
                        if (acceptance && run.strategy == "fixed") {
                            check(choice.endpoint.model == run.model && choice.endpoint.effort.name.lowercase() == run.effort &&
                                choice.upgrades.isEmpty() && choice.reason == null)
                        }
                        val priced = if (rates == null) choice else choice.copy(first = choice.first.copy(rates = rates))
                        task = AssistantTask(project, priced.endpoint, edit, newSession = history.isEmpty(),
                            maxRounds = rounds, budget = budget, route = priced, keyProvider = { key })
                        task.replay = tape
                        val result = if (observation == null) task.run(item.prompt, history, refs, current, {}, {})
                            else withContext(active.asContextElement(observation)) {
                                task.run(item.prompt, history, refs, current, {}, {})
                            }
                        val candidate = report.resolveSibling("candidate-$i-$trial-${item.id}.json")
                        if (routing) export(result, candidate, observation) else grade(item, result, source, candidate.takeIf { engineering })
                    } catch (_: ServiceProblem) {
                        if (task == null) "route_unavailable" else "service_problem"
                    }
                    java.lang.ref.Reference.reachabilityFence(document)
                    val metrics = task?.metrics() ?: TaskMetrics("route_unavailable", e.effort, System.currentTimeMillis(),
                        0, null, 0, 0, 0, null, null, null, emptyList())
                    val proof = tape?.proof()
                    if (comparison && stopped() == null) {
                        val billed = metrics.rounds - (proof?.reused ?: 0)
                        if (observation?.reservations != billed || observation.settlements != billed)
                            halt("observation_error")
                        else if (metrics.outcome == "incomplete" || metrics.traces.any {
                                it.issue == RoundIssue.STREAM_INCOMPLETE || it.issue == RoundIssue.STREAM_ERROR
                            }
                            || metrics.outcome == "request_error" && metrics.traces.lastOrNull()?.issue != RoundIssue.EMPTY_RESPONSE)
                            halt("service_interrupted")
                    }
                    if ((routing || comparison) && metrics.rounds == 0 && stopped() == null) halt("preflight_error")
                    if (metrics.rounds != 0 || stopped() == null) {
                        val record = Record(item.id, item.group, trial, failure == null, failure, metrics, proof, observation?.requests)
                        run.cases += record
                        if (routing) Files.writeString(journal, gson.toJson(listOf(i, record)) + "\n",
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                        if (!routing || ++completed % 64 == 0) checkpoint()
                        if (tape == null || stopped() != null) return
                        if (acceptance) {
                            // Only compare a realized switch with continuing the very same failed prefix.
                            val changed = metrics.traces.indexOfFirst { it.upgrade != null }
                            if (run.strategy == "adaptive" && changed > 0) attempt(2, trial, item, tape.fork(changed))
                            return
                        }
                        if (i != 0) return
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
                val arms = if (acceptance) 2 else runs.size
                checkpoint()
                kotlinx.coroutines.coroutineScope {
                    if (paired) {
                        check(runs.map { it.strategy } == listOf("delayed", "immediate", "keep") && skip.isEmpty())
                        for (trial in 1..repeats) for (item in tasks)
                            launch { gate.withPermit { attempt(0, trial, item, Tape()) } }
                    } else for (trial in 1..repeats) for (pos in tasks.indices) for (step in 0 until arms) {
                        val i = (step + pos + trial - 1 + offset) % arms
                        val item = tasks[(pos + if (routing || comparison) i * 5 else 0) % tasks.size]
                        if ("$i $trial ${item.id}" !in skip) launch {
                            gate.withPermit { attempt(i, trial, item, if (acceptance && i == 1) Tape() else null) }
                        }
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
