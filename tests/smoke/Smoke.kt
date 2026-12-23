package sandbox

import com.intellij.codeInsight.inline.completion.InlineCompletionProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationStarter
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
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
            val separate = defaults.copy(fill = Profile(Backend.OLLAMA, Backend.OLLAMA.base, "test-fill"))
            check(separate.target(true) == defaults.target(true) && separate.target(false) != defaults.target(false))
            report.appendText("PASS independent completion profile preserves default chat endpoint and model\n")
            ApplicationManager.getApplication().invokeAndWait {
                val project = ProjectManager.getInstance().defaultProject
                val a = SettingsPage()
                a.createComponent(); a.reset(); check(!a.isModified); a.disposeUIResources()
                val b = ProjectPage(project)
                b.createComponent(); b.reset(); check(!b.isModified)
                report.appendText("PASS settings and services\n")
                val panel = ChatPanel(project)
                check(panel.componentCount == 3)
                Disposer.dispose(panel)
                check(ChatFactory().javaClass.name.isNotBlank())
                check(AskSelection().javaClass.name.isNotBlank())
                report.appendText("PASS sidebar and editor action\n")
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
