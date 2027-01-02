package sandbox

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.WindowManager
import com.intellij.psi.PsiDocumentManager
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.awt.Component
import java.awt.Container
import java.io.File
import java.nio.file.Path
import javax.swing.AbstractButton

private fun buttons(root: Component): Sequence<AbstractButton> = sequence {
    if (root is AbstractButton && root.isShowing) yield(root)
    if (root is Container) for (child in root.components) yieldAll(buttons(child))
}

// The two versions run the same edit. Observe actual visible controls, without using the
// predictor's private state or assuming that registered actions are already available.
internal suspend fun visibleImpact(project: Project, root: Path, report: File) {
    val (source, extra, expected) = when (ApplicationInfo.getInstance().build.productCode) {
        "AI" -> Triple("data/profile/Users.kt", ", source: Source", setOf("app/profile/Legacy.java:4",
            "app/profile/View.kt:4", "features/profile/Feed.kt:2", "features/profile/Feed.kt:3", "checks/profile/UsersTest.kt:2"))
        "IU" -> Triple("data/profile/Accounts.java", ", String source", setOf("app/profile/AccountView.java:6", "app/profile/AccountView.java:7"))
        "PY" -> Triple("data/accounts.py", ", source", setOf("app/account_view.py:3"))
        else -> error("No reference fixture for this IDE")
    }
    val profile = Profile(Backend.COMPATIBLE, "http://127.0.0.1:1/v1", "no-external")
    service<Settings>().loadState(Config(profile, profile, dataConsent = true, configured = true))
    val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(source)))
    val manager = FileEditorManager.getInstance(project)
    val offset = root.resolve(source).toFile().readText().indexOf(')')
    val editor = withContext(Dispatchers.EDT) {
        checkNotNull(manager.openTextEditor(OpenFileDescriptor(project, file, offset), true)).also {
            it.caretModel.moveToOffset(offset)
        }
    }
    DumbService.getInstance(project).waitForSmartMode()
    delay(4000)
    val frame = withContext(Dispatchers.EDT) { checkNotNull(WindowManager.getInstance().getFrame(project)) }
    val enabled = ActionManager.getInstance().getAction("dev.luke.assistant.nextEdit") != null
    val version = checkNotNull(PluginManagerCore.getPlugin(PluginId.getId("dev.luke.assistant"))).version
    check(enabled == (version != "1.0.0")) { "Unexpected action registration for $version" }
    val start = System.nanoTime()
    withContext(Dispatchers.EDT) {
        check(editor.component.isShowing && manager.selectedTextEditor === editor)
        WriteCommandAction.runWriteCommandAction(project) {
            editor.document.insertString(offset, extra)
            editor.caretModel.moveToOffset(offset + extra.length)
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
    }
    fun elapsed() = (System.nanoTime() - start) / 1_000_000
    while (elapsed() < 5000) {
        delay(30)
        val hit = withContext(Dispatchers.EDT) {
            check(manager.selectedTextEditor === editor)
            val controls = buttons(frame).toList()
            val label = controls.firstOrNull { it.text.orEmpty().startsWith("待核对 · ") ||
                it.text.orEmpty().startsWith("下一处 · ") } ?: return@withContext null
            check(enabled && label.toolTipText in expected && label.text.startsWith("待核对"))
            check(controls.none { it.text == "预览改动" })
            if (expected.size > 1) check(controls.any { it.text == "共 ${expected.size} 处" })
            val whenVisible = elapsed()
            label.doClick(0)
            val next = checkNotNull(manager.selectedTextEditor)
            val path = checkNotNull(FileDocumentManager.getInstance().getFile(next.document)).path
            val target = path.removePrefix("$root/") + ":" + (next.caretModel.logicalPosition.line + 1)
            check(target == label.toolTipText && next.document.text == File(path).readText())
            "visibleMs=$whenVisible first=$target reported=${expected.size} beforeHint=0 userJumps=1 incorrectJumps=0"
        }
        if (hit != null) {
            report.appendText("PASS $source $hit\n")
            return
        }
    }
    check(!enabled) { "No visible signature suggestion after ${elapsed()}ms for $source" }
    report.appendText("PASS $source visibleMs=unavailable observedMs=${elapsed()} reported=0 beforeHint=0 userJumps=0 incorrectJumps=0\n")
}
