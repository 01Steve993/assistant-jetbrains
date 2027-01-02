package sandbox

import com.google.gson.JsonParser
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiDocumentManager
import com.sun.net.httpserver.HttpServer
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private val actions = listOf("Load", "Update", "Reset", "Remove", "Refresh", "Fetch", "Switch")

internal fun inferenceFiles(root: Path) {
    fun put(path: String, code: String) = root.resolve(path).toFile().writeText(code)
    put("data/forecast/Lookup.kt", "package forecast\n" +
        actions.joinToString("") { "fun order$it(id: Long): Long = id\n" })
    put("data/forecast/Lookup.java", "package forecast;\npublic class Lookup {\n" +
        actions.joinToString("") { "  public static long order$it(long id) { return id; }\n" } + "}\n")
    put("data/lookup.py", actions.joinToString("\n") { "def order$it(uid):\n    return uid\n" })
    val imports = "from lookup import " + actions.joinToString { "order$it" } + "\n\n"
    for (suffix in listOf("", "Test")) {
        val name = "OrderView$suffix"
        val param = if (suffix.isEmpty()) "currentSource" else "fallbackSource"
        put("app/forecast/$name.kt", "package forecast\n" + actions.joinToString("") {
            "fun screen$it$suffix(id: Long, $param: String) = order$it(id)\n"
        })
        put("app/forecast/$name.java", "package forecast;\nclass $name {\n" + actions.joinToString("") {
            "  long screen$it(long id, String $param) { return Lookup.order$it(id); }\n"
        } + "}\n")
        put("app/$name.py", imports + actions.joinToString("\n") {
            "def screen$it(uid, $param):\n    return order$it(uid)\n"
        })
    }
}

internal suspend fun predictionTest(project: Project, root: Path, ext: String, report: File) {
    val source = if (ext == "py") "data/lookup.py" else "data/forecast/Lookup.$ext"
    val target = if (ext == "py") "app/OrderView.py" else "app/forecast/OrderView.$ext"
    val signature = when (ext) {
        "py" -> ", source"
        "java" -> ", String source"
        else -> ", source: String"
    }
    val manager = FileEditorManager.getInstance(project)
    val predictions = project.service<NextEdits>()
    val owner = service<Settings>()
    val original = settings()
    val counter = service<PredictionUsage>()
    val oldDay = counter.state
    val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(source)))
    val requests = CopyOnWriteArrayList<String>()
    val questions = CopyOnWriteArrayList<String>()
    val blocked = CountDownLatch(1)
    val preempted = CountDownLatch(1)
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val profile = Profile(Backend.COMPATIBLE, "http://127.0.0.1:${server.address.port}/v1", "local-fill")
    val cfg = original.copy(fill = profile, chat = profile.copy(model = "local-ask"), share = false,
        fillTokenLimit = 19, nextEdits = true).withPrice(profile.endpoint("fill"), PriceFields("1", "2"))
    val attr = CredentialAttributes(cfg.target(false).keyId, "API key")
    server.createContext("/v1/completions") { ex ->
        ex.use {
            val body = it.requestBody.readAllBytes().decodeToString()
            requests.add(body)
            if ("orderUpdate" in body) blocked.await(8, TimeUnit.SECONDS)
            if ("orderFetch" in body) preempted.await(8, TimeUnit.SECONDS)
            val value = if ("orderReset" in body) "unknownValue" else "currentSource"
            val response = """data: {"choices":[{"text":"$value","finish_reason":"stop"}],"usage":{"prompt_tokens":50,"completion_tokens":2}}""" + "\n\n"
            try {
                it.responseHeaders.add("Content-Type", "text/event-stream")
                it.sendResponseHeaders(200, 0)
                it.responseBody.write(response.toByteArray())
            } catch (_: java.io.IOException) { /* client cancelled */ }
        }
    }
    server.createContext("/v1/chat/completions") { ex ->
        ex.use {
            questions += it.requestBody.readAllBytes().decodeToString()
            val response = """data: {"choices":[{"delta":{"content":"调用点需要核对。"},"finish_reason":"stop"}]}""" + "\n\n"
            it.responseHeaders.add("Content-Type", "text/event-stream")
            it.sendResponseHeaders(200, 0)
            it.responseBody.write(response.toByteArray())
        }
    }
    server.start()
    fun field(name: String): Any? = predictions.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(predictions)
    fun preview() = (field("plan") as? NextEditPlan)?.sites?.firstOrNull()?.canPreview == true
    suspend fun await(label: String, condition: () -> Boolean) {
        check(withTimeoutOrNull(14000) {
            while (!withContext(Dispatchers.EDT) { condition() }) delay(30)
            true
        } == true) { "$label timed out. ${requests.size} fills, ${counter.summary()}" }
    }
    try {
        PasswordSafe.instance.set(attr, Credentials("API key", "simulated"), true)
        val editor = withContext(Dispatchers.EDT) {
            owner.loadState(cfg)
            checkNotNull(manager.openTextEditor(OpenFileDescriptor(project, file, 0), true))
        }
        val doc = editor.document
        suspend fun edit(action: String, dismissed: Boolean = false) {
            DumbService.getInstance(project).waitForSmartMode()
            val position = withContext(Dispatchers.EDT) {
                PsiDocumentManager.getInstance(project).commitAllDocuments()
                val text = doc.text
                val offset = text.indexOf(')', text.indexOf("order$action("))
                editor.caretModel.moveToOffset(offset)
                offset
            }
            await("pre-edit identity for $action") { field("warmed") != null }
            withContext(Dispatchers.EDT) {
                WriteCommandAction.runWriteCommandAction(project) {
                    doc.insertString(position, ", ")
                    doc.insertString(position + 2, signature.drop(2))
                    editor.caretModel.moveToOffset(position + signature.length)
                }
            }
            if (dismissed) {
                withTimeout(8000) { withContext(Dispatchers.EDT) { field("settle") as Job }.join() }
                check(withContext(Dispatchers.EDT) { field("plan") == null })
                return
            }
            await("local references for $action") { field("plan") != null }
            val next = withContext(Dispatchers.EDT) { field("plan") as NextEditPlan }
            check(next.sites.size == 2 && next.sites.first().site.path == target) {
                "Bad candidate ordering ${next.sites.map { it.label }}"
            }
        }
        edit("Load")
        await("approved variable") { preview() }
        val request = JsonParser.parseString(requests.single()).asJsonObject
        check(request["max_tokens"].asInt == 19 && request["model"].asString == "local-fill")
        check("currentSource" in request["prompt"].asString && "fallbackSource" !in request.toString())
        check(counter.state.sent == 1 && counter.state.known == 1)
        val plan = withContext(Dispatchers.EDT) { field("plan") as NextEditPlan }
        check(plan.sites.first().edit?.replacement == ", currentSource" && !plan.sites.last().canPreview)
        val task = AssistantTask(project, cfg.forMode(false), false, keyProvider = { "simulated" })
        val answer = task.run("刚才改动签名会影响哪些调用？", emptyList(), emptyList(), file, {}, {})
        check(answer.proposal == null && target in answer.files && questions.size == 1 &&
            "prior declaration" in questions.first() && "OrderViewTest" in questions.first()) {
            "Previous reference evidence not carried into impact question"
        }
        report.appendText("PASS pre-edit callers carried into read-only impact question\n")
        val adjusted = withContext(Dispatchers.EDT) {
            predictions.jump()
            val caller = checkNotNull(manager.selectedTextEditor)
            val link = plan.sites.first()
            val part = checkNotNull(link.edit)
            WriteCommandAction.runWriteCommandAction(project) {
                caller.document.insertString(part.start, ", ")
                caller.document.insertString(part.start + 2, "currentSource")
                caller.caretModel.moveToOffset(part.start + 15)
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            caller.document.text
        }
        val repaired = plan.sites.first().site
        val checked = ProjectFiles(project, project.policy()).referencesAt(repaired.target.file,
            repaired.range.first, repaired.target.document.modificationStamp)
        check(checked.declaration?.path == source && !checked.stale) { "Repaired caller resolution failed: ${checked.reason}" }
        report.appendText("PASS updated caller resolves to the original declaration, incomplete callers=${checked.partial} ambiguous=${checked.ambiguous}\n")
        await("next caller after manual edit") {
            val rest = field("plan") as? NextEditPlan
            rest?.sites?.singleOrNull()?.site?.path?.contains("OrderViewTest") == true
        }
        delay(350)
        check(requests.size == 1 && !preview() && "currentSource)" in adjusted)
        withContext(Dispatchers.EDT) {
            check(manager.openTextEditor(OpenFileDescriptor(project, file, 0), true) === editor)
        }
        report.appendText("PASS manual repair of a known caller advances to the remaining test without another request\n")
        edit("Update")
        await("delayed prediction") { requests.size == 2 }
        withContext(Dispatchers.EDT) {
            WriteCommandAction.runWriteCommandAction(project) { doc.insertString(doc.textLength, "\n") }
        }
        blocked.countDown()
        delay(700)
        check(!preview() && !plan.current(project))
        edit("Reset")
        await("untrusted variable") { requests.size == 3 && counter.state.known == 2 }
        delay(150)
        check(!preview() && counter.state.sent == 3)
        edit("Fetch")
        await("in-flight estimate") { requests.size == 4 }
        predictions.ordinaryCompletion()
        preempted.countDown()
        delay(400)
        check(!preview() && counter.state.sent == 4 && counter.state.known == 2)
        edit("Refresh")
        await("user dismissal") { preview() && requests.size == 5 }
        withContext(Dispatchers.EDT) {
            val strip = checkNotNull(field("strip"))
            val row = strip.javaClass.getDeclaredField("row").apply { isAccessible = true }.get(strip) as java.awt.Container
            val actions = row.components.filterIsInstance<java.awt.Container>().flatMap { it.components.toList() }
            actions.filterIsInstance<javax.swing.JButton>().single {
                it.accessibleContext.accessibleName == "忽略这次建议"
            }.doClick()
            check(field("plan") == null)
            val at = doc.text.indexOf(')', doc.text.indexOf("orderRefresh("))
            WriteCommandAction.runWriteCommandAction(project) {
                doc.deleteString(at - signature.length, at)
                editor.caretModel.moveToOffset(0)
            }
        }
        delay(800)
        edit("Refresh", dismissed = true)
        check(requests.size == 5)
        report.appendText("PASS ordinary completion preempts late response, explicitly dismissed change stays hidden\n")
        counter.loadState(PredictionDay(LocalDate.now().toString(), PredictionUsage.LIMIT))
        edit("Remove")
        delay(300)
        check(!preview() && requests.size == 5)
        owner.loadState(cfg.copy(dataConsent = false))
        await("permission revoked") { field("plan") == null }
        check(requests.size == 5)
        report.appendText("PASS coalescing, two callers, strict variable, revoked and late results, quota, missing receipt\n")
        val other = root.resolveSibling("alternate")
        if (!java.awt.GraphicsEnvironment.isHeadless() && other.toFile().isDirectory) {
            withContext(Dispatchers.EDT) { owner.loadState(cfg) }
            edit("Switch")
            com.intellij.ide.trustedProjects.TrustedProjects.setProjectTrusted(other, true)
            val second = checkNotNull(com.intellij.openapi.project.ex.ProjectManagerEx.getInstanceEx()
                .openProjectAsync(other, com.intellij.ide.impl.OpenProjectTask.build().withForceOpenInNewFrame(true)))
            // The sandbox runs behind the user's IDE. Deliver the AWT focus event to the plugin
            // listeners with the two real project frames without stealing system focus.
            check(withContext(Dispatchers.EDT) {
                val windows = com.intellij.openapi.wm.WindowManager.getInstance()
                val firstFrame = checkNotNull(windows.getFrame(project))
                val secondFrame = checkNotNull(windows.getFrame(second))
                check(firstFrame !== secondFrame)
                val keyboard = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
                val event = java.beans.PropertyChangeEvent(keyboard, "activeWindow", firstFrame, secondFrame)
                for (listener in keyboard.getPropertyChangeListeners("activeWindow")) {
                    if (listener.javaClass.classLoader === predictions.javaClass.classLoader)
                        listener.propertyChange(event)
                }
                field("plan") == null && field("strip") == null
            }) {
                "Previous project retained a next-edit prediction after focus changed"
            }
            check(requests.size == 5)
            report.appendText("PASS injected focus change between two real frames clears the first project's location and preview\n")
        }
    } finally {
        blocked.countDown()
        preempted.countDown()
        server.stop(0)
        PasswordSafe.instance.set(attr, null, true)
        withContext(Dispatchers.EDT) { owner.loadState(original) }
        counter.loadState(oldDay)
    }
}
