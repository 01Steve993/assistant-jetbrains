package sandbox

import com.intellij.codeInsight.inline.completion.InlineCompletionProvider
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationStarter
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Disposer
import com.intellij.util.xmlb.XmlSerializer
import dev.luke.assistant.*
import java.io.File
import kotlin.system.exitProcess

class Smoke : ApplicationStarter {
    override val requiredModality: Int get() = ApplicationStarter.NOT_IN_EDT
    override val isHeadless: Boolean get() = java.awt.GraphicsEnvironment.isHeadless()
    override fun main(args: List<String>) {
        val report = File(System.getProperty("sandbox.report"))
        try {
            report.writeText("Build " + ApplicationInfo.getInstance().build + "\n")
            val providers = InlineCompletionProvider.EP_NAME.extensionList
            check(providers.count { it is InlineProvider } == 1) { providers.toString() }
            check(Client.payload(settings().target(false), null, Infill("a", "b")).contains("suffix"))
            report.appendText("PASS inline provider and model codecs\n")
            val defaults = Config()
            val custom = defaults.withEffort(Effort.MAX).copy(chat = Profile(Backend.COMPATIBLE, Backend.COMPATIBLE.base,
                "gpt-6.3-astra")).withEffort(Effort.XHIGH)
            val restored = XmlSerializer.deserialize(XmlSerializer.serialize(custom), Config::class.java)
            check(restored.target(true).effort == Effort.XHIGH && restored.copy(chat = defaults.chat).target(true).effort == Effort.MAX)
            report.appendText("PASS DeepSeek and GPT reasoning preferences survive IDE XML serialization\n")
            val info = ModelInfo("deepseek/deepseek-v4.1-flash-1214", effortLevels = listOf(Effort.NONE, Effort.HIGH))
            val router = defaults.copy(chat = Profile(Backend.OPENROUTER, Backend.OPENROUTER.base, info.id))
                .withEffort(Effort.NONE, info = info).withEffort(Effort.HIGH, editing = true, info = info)
            val reloaded = XmlSerializer.deserialize(XmlSerializer.serialize(router), Config::class.java)
            check(reloaded.forMode(false).effort == Effort.NONE && reloaded.forMode(true).effort == Effort.HIGH)
            report.appendText("PASS OpenRouter chat and edit effort survive IDE XML serialization\n")
            val route = custom.withModel("gpt-5.4", true).withEffort(Effort.HIGH, true)
            val billed = route.withPrice(route.forMode(true), PriceFields("0.30", "1.2", "0.03"))
            val saved = XmlSerializer.deserialize(XmlSerializer.serialize(billed), Config::class.java)
            check(saved.forMode(false) == custom.target(true) && saved.forMode(true) == route.forMode(true))
            val auto = route.withModel(AUTO_MODEL, false)
            check(XmlSerializer.deserialize(XmlSerializer.serialize(auto), Config::class.java) == auto)
            report.appendText("PASS automatic routes survive IDE XML serialization\n")
            check(saved.priceFor(saved.forMode(true)) == PriceFields("0.30", "1.2", "0.03"))
            report.appendText("PASS mode routing and model prices survive IDE XML serialization\n")
            val separate = defaults.copy(fill = Profile(Backend.OLLAMA, Backend.OLLAMA.base, "test-fill"))
            check(separate.target(true) == defaults.target(true) && separate.target(false) != defaults.target(false))
            report.appendText("PASS independent completion profile preserves default chat endpoint and model\n")
            ApplicationManager.getApplication().invokeAndWait {
                val project = ProjectManager.getInstance().defaultProject
                val a = SettingsPage()
                val ui = a.createComponent()
                a.reset()
                check(!a.isModified)
                val consent = ui.components.filterIsInstance<javax.swing.JCheckBox>().single {
                    it.text.startsWith("允许向所选服务")
                }
                check(!consent.isSelected)
                consent.doClick()
                check(a.isModified)
                a.apply()
                check(settings().canSendCode() && !a.isModified)
                val legacy = settings().copy(dataConsent = false)
                val state = XmlSerializer.serialize(legacy)
                check(!XmlSerializer.deserialize(state, Config::class.java).canSendCode())
                consent.doClick()
                a.apply()
                check(!settings().canSendCode())
                if (!isHeadless) verifyServices(a, ui, report)
                service<Settings>().loadState(defaults)
                a.disposeUIResources()
                report.appendText("PASS explicit opt-in, revocation and no implicit legacy consent\n")
                val b = ProjectPage(project)
                b.createComponent(); b.reset(); check(!b.isModified)
                report.appendText("PASS settings and services\n")
                val panel = ChatPanel(project)
                check(panel.componentCount == 3)
                if (!isHeadless) verifySetup(report)
                Disposer.dispose(panel)
                check(ChatFactory().javaClass.name.isNotBlank())
                val actions = ActionManager.getInstance()
                val ask = actions.getAction("dev.luke.assistant.ask")
                check(ask is AskSelection && ask.templatePresentation.text == "在 CodeTwill 中提问")
                val edit = actions.getAction("dev.luke.assistant.edit")
                check(edit is EditFiles && edit.templatePresentation.text == "添加到 CodeTwill 编辑上下文")
                report.appendText("PASS sidebar and registered CodeTwill editor and project actions\n")
            }
            if (System.getProperty("sandbox.project") != null) kotlinx.coroutines.runBlocking { editorTest(report) }
            report.appendText("OK\n")
            exitProcess(0)
        } catch (ex: Throwable) {
            report.appendText(ex.stackTraceToString())
            exitProcess(1)
        }
    }
}
