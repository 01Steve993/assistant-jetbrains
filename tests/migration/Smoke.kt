package sandbox

import com.intellij.configurationStore.StoreUtil
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.PasswordSafeSettings
import com.intellij.credentialStore.ProviderType
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationStarter
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.JDOMUtil
import com.intellij.util.xmlb.XmlSerializer
import dev.luke.assistant.*
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

private const val address = "https://codetwill-migration.invalid/v1"

private fun fixture(): Config {
    val initial = Config(chat = Profile(Backend.COMPATIBLE, address, "fixture/deepseek-flash"),
        fill = Profile(Backend.COMPATIBLE, address, "fixture-fill"), share = false,
        enabled = false, configured = true, dataConsent = true, fillTokenLimit = 203, pasteWithStyle = false)
        .withModel("fixture-edit", true).withEffort(Effort.MAX)
    return initial.withWindow(initial.forMode(true), 65536)
        .withPrice(initial.forMode(false), PriceFields("1.125", "3.25", "0.1"))
        .withPrice(initial.forMode(true), PriceFields("2", "4.50", "0.25"))
        .withPrice(initial.target(false), PriceFields("0.2", "0.25", "0.01"))
}

private suspend fun checkCredentials(config: Config, path: Path) {
    check(service<PasswordSafeSettings>().providerType == ProviderType.MEMORY_ONLY)
    val safe = PasswordSafe.instance
    check(safe.isMemoryOnly)
    val ids = listOf("dev.luke.assistant/chat/$address", "dev.luke.assistant/fill/$address")
    check(listOf(config.target(true).keyId, config.target(false).keyId) == ids)
    check(config.forMode(true).keyId == ids.first())
    if (Files.exists(path)) check(Files.readAllLines(path) == ids) else Files.write(path, ids)
    check(Keys.read(config.target(true)).isEmpty() && Keys.read(config.target(false)).isEmpty())
    val attrs = ids.map { CredentialAttributes(it, "API key") }
    try {
        attrs.forEachIndexed { i, attr -> safe.set(attr, Credentials("API key", "private-probe-$i"), true) }
        check(Keys.read(config.forMode(false)) == "private-probe-0")
        check(Keys.read(config.forMode(true)) == "private-probe-0")
        check(Keys.read(config.target(false)) == "private-probe-1")
    } finally {
        attrs.forEach { safe.set(it, null, true) }
    }
}

/** Compile separately against each tested JAR and use only this disposable IDE profile. */
class Smoke : ApplicationStarter {
    override val requiredModality get() = ApplicationStarter.NOT_IN_EDT
    override val isHeadless = true

    override fun main(args: List<String>) {
        val report = Path.of(System.getProperty("sandbox.report"))
        val root = report.parent
        val xml = root.resolve("settings.xml")
        val policy = root.resolve("policy.xml")
        val journal = root.resolve("history.json")
        val keys = root.resolve("credential-ids.txt")
        val options = root.resolve("config/options")
        val previous = System.getProperty("sandbox.previous")
        try {
            check(Path.of(System.getProperty("user.home")) == root.resolve("home"))
            check(Path.of(PathManager.getConfigPath()) == root.resolve("config"))
            check(Path.of(PathManager.getSystemPath()) == root.resolve("system"))
            val project = ProjectManager.getInstance().defaultProject
            val store = History(project)
            val history = root.resolve("system/assistant/${project.locationHash}.json")
            val base = fixture()
            val priorPrediction = Files.isRegularFile(options.resolve("CodeTwillPredictionUsage.xml"))
            check(previous != "1.1.0" || priorPrediction)
            val expected = if (priorPrediction) predictionSettings(base) else base
            val config = service<Settings>()
            val projectSettings = project.service<ProjectSettings>()
            val saved = Policy(enabled = false, smart = false, exclusions = "private/**")
            val entries = listOf(false, true).map { edit ->
                val e = expected.forMode(edit)
                Conversation("case-$edit", mutableListOf(Exchange("fixture", "answer", e.base, e.model,
                    listOf("Example.kt"), edit, true, compressed = true, metrics = TaskMetrics("ok", Effort.MAX,
                    1, 100, 20, 0, 0, 0, null, null, null, emptyList()))), edit, "fixture")
            }
            check(runBlocking { store.load() }.isEmpty())
            val fromModern = previous == "1.0.0" || previous == "1.1.0"
            if (fromModern) prepare(saved, entries, expected)
            if (previous != null) {
                check(projectSettings.state == saved) { "IDE did not restore the expected project policy" }
                check(XmlSerializer.deserialize(JDOMUtil.load(policy), Policy::class.java) == saved)
                val json = Files.readString(journal)
                check(("checkpoint" in json) == fromModern && ("checks" in json) == fromModern)
                check("private-probe" !in json && "\"execution\"" !in json && "\"command\"" !in json)
                val serialized = if (previous == "1.1.0") predictionSettings(base) else base
                check(XmlSerializer.deserialize(JDOMUtil.load(xml), Config::class.java) == serialized)
                check(config.state == expected) { "IDE did not restore model preferences, prediction opt-out or cache write rates" }
                Files.createDirectories(history.parent)
                Files.copy(journal, history)
                val loaded = runBlocking { store.load() }
                check(loaded == entries)
                checkRestored(loaded)
            } else {
                check(projectSettings.state == Policy())
                check(!config.state.canSendCode())
                projectSettings.loadState(saved)
                config.loadState(expected)
            }
            runBlocking { checkCredentials(config.state, keys) }
            if (!fromModern) prepare(projectSettings.state, entries, expected)
            val prediction = checkPrediction(priorPrediction)
            config.loadState(predictionSettings(config.state))
            JDOMUtil.write(XmlSerializer.serialize(projectSettings.state), policy)
            check(XmlSerializer.deserialize(JDOMUtil.load(policy), Policy::class.java) == projectSettings.state)
            JDOMUtil.write(XmlSerializer.serialize(config.state), xml)
            check(XmlSerializer.deserialize(JDOMUtil.load(xml), Config::class.java) == config.state)
            runBlocking { store.save(entries) }
            val restored = runBlocking { store.load() }
            check(restored == entries)
            checkRestored(restored)
            checkOutput(root, restored, Files.readString(history))
            StoreUtil.saveSettings(ApplicationManager.getApplication(), true)
            val persisted = listOf(xml, keys, policy, history, options.resolve("Assistant.xml"), options.resolve("project.default.xml"))
            check(persisted.none { "private-probe" in Files.readString(it) })
            val preferences = options.resolve("CodeTwillPreferences.xml")
            if (Files.exists(preferences)) check("private-probe" !in Files.readString(preferences))
            Files.copy(history, journal, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            Files.writeString(report, "PASS isolated preferences, 3 model IDs and prices, in-memory PasswordSafe, " +
                "project policy, chat + edit history, transient summaries, verification state. $prediction\nOK\n")
            exitProcess(0)
        } catch (failure: Throwable) {
            Files.writeString(report, failure.stackTraceToString())
            exitProcess(1)
        }
    }
}
