package sandbox

import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiDocumentManager
import dev.luke.assistant.*
import kotlinx.coroutines.*
import java.io.File

suspend fun referenceChecks(files: ProjectFiles, report: File) {
    val python = ApplicationInfo.getInstance().build.productCode == "PY"
    val project = files.project
    val manager = FileDocumentManager.getInstance()
    val loader = ProjectSearch(files)
    suspend fun find(path: String, name: String, limit: Int = 24): ReferenceResult {
        val source = checkNotNull(loader.resolve(path))
        val doc = readAction { checkNotNull(manager.getDocument(source)) }
        val offset = doc.immutableCharSequence.indexOf(name)
        check(offset >= 0)
        return files.referencesAt(source, offset, doc.modificationStamp, limit)
    }
    fun ReferenceResult.locations() = references.filter { it.invocation }.map { "${it.path}:${it.line}" }.sorted()
    val path = if (python) "data/accounts.py" else "data/profile/Users.kt"
    val name = if (python) "load_account" else "loadUser"
    val result = find(path, name)
    val declaration = checkNotNull(result.declaration) { result.reason.orEmpty() }
    val source = declaration.target
    val offset = declaration.range.first
    check(source.snap.text.substring(declaration.range) == name && !result.stale)
    check(result.references.none { "hidden" in it.path.lowercase() || it.target.currentOnly })
    val expected = if (python) listOf("app/account_view.py:3") else
        listOf("app/profile/Legacy.java:4", "app/profile/View.kt:4", "checks/profile/UsersTest.kt:2", "features/profile/Feed.kt:2")
    check(result.locations() == expected) { "PSI references ${result.locations()} ${result.reason}" }
    val alias = result.references.single { it.invocation && it.path.endsWith(if (python) "account_view.py" else "View.kt") }
    check(alias.target.snap.text.substring(alias.range) == "fetch")
    val fromCall = files.referencesAt(alias.target.file, alias.range.first, alias.target.snap.stamp)
    check(fromCall.declaration?.path == path && fromCall.declaration.range == declaration.range)
    if (python) {
        check(result.partial && result.ambiguous && result.references.any { it.imported })
        val dynamic = files.referencesAt(alias.target.file, alias.target.snap.text.lastIndexOf("load_account"), alias.target.snap.stamp)
        check(dynamic.ambiguous && dynamic.declaration == null && dynamic.references.isEmpty())
        val response = ProjectSearch(files).execute(ToolCall("find_references", name))
        check("app/account_view.py:3 " in response && "app/account_view.py:5 " !in response && "Partial" in response)
        report.appendText("PASS Python alias resolved through import, dynamic receiver uncertain and hidden source omitted\n")
    } else {
        check(!result.ambiguous && !result.partial) { result.reason.orEmpty() }
        check(result.references.single { it.methodReference }.path == "features/profile/Feed.kt")
        val extension = find(path, "decorateId")
        check(extension.locations() == listOf("app/profile/View.kt:6"))
        check(extension.references.none { it.path == "app/profile/View.kt" && it.line == 9 })
        val java = find("data/profile/Accounts.java", "fetchAccount")
        check(java.locations() == listOf("app/profile/AccountView.java:7"))
        check(java.references.single { it.methodReference }.line == 6)
        check(java.references.none { it.path == "app/profile/AccountView.java" && it.line == 9 })
        val kdoc = alias.target.snap.text.indexOf("[decorate]") + 1
        val comment = files.referencesAt(alias.target.file, kdoc, alias.target.snap.stamp)
        check(comment.declaration == null && comment.references.isEmpty())
        val limited = find(path, name, 1)
        check(limited.partial && limited.references.size == 1)
        val ambiguous = ProjectSearch(files).execute(ToolCall("find_references", "profile.loadUser"))
        check("Ambiguous" in ambiguous) { ambiguous }
        val exact = ProjectSearch(files, "修改 profile.loadUser(id: Long) 增加必填参数 source: Source")
        val calls = exact.execute(ToolCall("find_references", "profile.loadUser"))
        check(expected.all { "$it " in calls } && "app/profile/View.kt:5 " !in calls && "Legacy.java:5 " !in calls &&
            "Other.kt" !in calls && "Hidden.kt" !in calls && "[method reference]" in calls) { calls }
        val selected = ProjectSearch(files)
        val attachment = Attachment.selection(source.file, source.document, offset, offset + name.length)
        selected.excerpt(source.file, 1, 1, 1200, attachment)
        val scoped = selected.execute(ToolCall("find_references", name), source.file)
        check(expected.all { "$it " in scoped } && "Other.kt" !in scoped && "Legacy.java:5 " !in scoped) { scoped }
        report.appendText("PASS Kotlin/Java overload identity, static import, alias, extension, method reference and test source\n")
    }
    val denied = ProjectFiles(project, files.policy.copy(exclusions = path))
    val refused = denied.referencesAt(source.file, offset, source.snap.stamp)
    check(refused.declaration == null && refused.references.isEmpty())
    val restricted = ProjectFiles(project, files.policy.copy(exclusions = alias.path))
    val filtered = restricted.referencesAt(source.file, offset, source.snap.stamp)
    check(filtered.declaration?.path == path && filtered.references.none { it.path == alias.path })
    coroutineScope {
        val lookup = async(start = CoroutineStart.UNDISPATCHED) {
            files.referencesAt(source.file, offset, source.snap.stamp)
        }
        lookup.cancel()
        check(runCatching { lookup.await() }.exceptionOrNull() is CancellationException)
    }
    val stale = files.referencesAt(source.file, offset, source.snap.stamp + 1)
    check(stale.stale && stale.references.isEmpty())
    DumbService.getInstance(project).runInDumbMode("Reference query") {
        val unavailable = files.referencesAt(source.file, offset, source.snap.stamp)
        check(unavailable.partial && unavailable.references.isEmpty())
        val fallback = ProjectSearch(files).execute(ToolCall("find_references", name))
        check("Partial results" in fallback && alias.path in fallback)
    }
    suspend fun revise(text: String) = withContext(Dispatchers.EDT) {
        WriteCommandAction.runWriteCommandAction(project) { source.document.setText(text) }
        PsiDocumentManager.getInstance(project).commitDocument(source.document)
    }
    try {
        val replacement = if (python) source.snap.text.replace("load_account(user_id)", "load_account(user_id, source)")
            else source.snap.text.replace("loadUser(id: Long)", "loadUser(id: Long, source: Source)")
        revise(replacement)
        val outdated = files.referencesAt(source.file, offset, source.snap.stamp)
        check(outdated.stale && outdated.references.isEmpty() && !source.valid(project))
        check(readAction { alias.target.valid(project) })
        val after = files.referencesAt(source.file, offset, source.document.modificationStamp)
        check(!after.stale && after.declaration?.target?.snap?.text == replacement)
        check(after.references.none { it.path == "app/profile/Other.kt" || it.path == "app/profile/View.kt" && it.line == 5 })
        val unsaved = ProjectFiles(project, files.policy, savedOnly = true)
        check(unsaved.referencesAt(source.file, offset, source.document.modificationStamp).declaration == null)
    } finally {
        revise(source.snap.text)
    }
    report.appendText("PASS declined excluded, stale and unsaved references, text fallback during indexing\n")
}
