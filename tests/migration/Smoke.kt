package sandbox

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

/** Compile this probe separately against each tested JAR. No access to the user's IDE profile or keychain. */
class Smoke : ApplicationStarter {
    override val requiredModality get() = ApplicationStarter.NOT_IN_EDT
    override val isHeadless = true

    override fun main(args: List<String>) {
        val report = Path.of(System.getProperty("sandbox.report"))
        val root = report.parent
        val xml = root.resolve("settings.xml")
        val journal = root.resolve("history.json")
        val keys = root.resolve("credential-ids.txt")
        try {
            check(Path.of(PathManager.getSystemPath()) == root.resolve("system"))
            val project = ProjectManager.getInstance().defaultProject
            val store = History(project)
            val history = root.resolve("system/assistant/${project.locationHash}.json")
            val expected = Config(enabled = false, configured = true, dataConsent = true,
                fillTokenLimit = 203, pasteWithStyle = false).withEffort(Effort.MAX)
            val config = service<Settings>()
            check(!config.state.canSendCode())
            val entries = listOf(false, true).map { edit ->
                val e = expected.forMode(edit)
                Conversation("case-$edit", mutableListOf(Exchange("fixture", "answer", e.base, e.model,
                    listOf("Example.kt"), edit, true, compressed = true)), edit, "fixture")
            }
            if (Files.exists(xml)) {
                config.loadState(XmlSerializer.deserialize(JDOMUtil.load(xml), Config::class.java))
                check(config.state == expected)
                check(Files.readAllLines(keys) == listOf(config.state.target(true).keyId, config.state.target(false).keyId))
                Files.createDirectories(history.parent)
                Files.copy(journal, history)
                check(runBlocking { store.load() } == entries)
            } else {
                config.loadState(expected)
                Files.write(keys, listOf(expected.target(true).keyId, expected.target(false).keyId))
            }
            JDOMUtil.write(XmlSerializer.serialize(config.state), xml)
            runBlocking { store.save(entries) }
            check(runBlocking { store.load() } == entries)
            Files.copy(history, journal, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            Files.writeString(report, "PASS isolated XML, credential IDs, mode histories and compression flags\nOK\n")
            exitProcess(0)
        } catch (failure: Throwable) {
            Files.writeString(report, failure.stackTraceToString())
            exitProcess(1)
        }
    }
}
