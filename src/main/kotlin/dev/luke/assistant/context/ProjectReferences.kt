package dev.luke.assistant

import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.*
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import kotlinx.coroutines.*
import java.nio.file.NoSuchFileException

/** Inclusive UTF-16 name range and one-based line in target.snap. Alias ranges use the local spelling. */
internal data class ReferenceSite(
    val target: Target, val path: String, val range: IntRange, val line: Int,
    val invocation: Boolean, val methodReference: Boolean, val imported: Boolean
)

/** Only uniquely resolved project sites. A partial result never proves absence. */
internal data class ReferenceResult(
    val declaration: ReferenceSite?, val references: List<ReferenceSite>, val partial: Boolean,
    val ambiguous: Boolean, val stale: Boolean, val reason: String?
)

private fun unavailable(reason: String, ambiguous: Boolean = false, stale: Boolean = false) =
    ReferenceResult(null, emptyList(), true, ambiguous, stale, reason)

/**
 * Capture before changing a signature, from a committed declaration name or resolved reference.
 * Revalidate the declaration and consumer snapshots at the point of use. After a signature change,
 * broken calls can resolve to another overload, so a fresh lookup cannot reconstruct prior links.
 */
internal suspend fun ProjectFiles.referencesAt(file: VirtualFile, offset: Int, stamp: Long, limit: Int = 24): ReferenceResult =
    withContext(Dispatchers.IO) {
        require(limit in 1..128)
        if (!policy.enabled || !policy.smart || project.isDisposed) return@withContext unavailable("Project lookup unavailable")
        val active = project.policy()
        if (!active.enabled || !active.smart) return@withContext unavailable("Project lookup disabled")
        val scope = if (active.exclusions == policy.exclusions || active.exclusions.isBlank()) this@referencesAt
            else ProjectFiles(project, policy.copy(exclusions = policy.exclusions + "\n" + active.exclusions), savedOnly)
        if (DumbService.isDumb(project)) return@withContext unavailable("IDE indexes unavailable")
        try {
            withTimeoutOrNull(5000) { ReferenceLookup(scope, limit, active).search(file, offset, stamp) }
                ?: unavailable("IDE reference search timed out")
        } catch (_: IndexNotReadyException) {
            unavailable("IDE indexes unavailable")
        } catch (_: NoSuchFileException) {
            unavailable("File moved or removed", stale = true)
        }
    }

private data class Position(val file: VirtualFile, val range: IntRange)

private fun PsiNameIdentifierOwner.position(): Position? {
    val id = nameIdentifier ?: return null
    val file = id.containingFile?.virtualFile ?: return null
    val range = id.textRange
    return Position(file, range.startOffset until range.endOffset)
}

private fun PsiFile.declarationAt(offset: Int) = generateSequence(findElementAt(offset)) { it.parent }
    .takeWhile { it !is PsiFile }.filterIsInstance<PsiNameIdentifierOwner>()
    .firstOrNull { it.nameIdentifier?.textRange?.contains(offset) == true }

// Java light methods navigate back to Kotlin declarations. PyCharm can return both a function
// and its import binding, so follow that binding only if its own reference resolves to the same name.
private fun PsiReference.resolved(): Position? {
    if (this !is PsiPolyVariantReference) return (resolve()?.navigationElement as? PsiNameIdentifierOwner)?.position()
    var target: Position? = null
    for (result in multiResolve(false)) {
        if (!result.isValidResult) return null
        val candidate = result.element?.navigationElement ?: return null
        val owner = if (candidate is PsiNameIdentifierOwner) candidate else {
            val file = element.containingFile
            if (file.virtualFile?.extension != "py" || candidate.containingFile != file) return null
            file.findReferenceAt(candidate.textOffset)?.resolve()?.navigationElement as? PsiNameIdentifierOwner ?: return null
        }
        val position = owner.position() ?: return null
        if (target != null && position != target) return null
        target = position
    }
    return target
}

// The remaining old calls may no longer resolve. Check just the call the user has repaired.
internal suspend fun ProjectFiles.resolvesTo(caller: Target, offset: Int, owner: Target, name: Int): Boolean {
    if (!allowed(caller.file) || !allowed(owner.file)) return false
    return readAction {
        val manager = PsiDocumentManager.getInstance(project)
        if (DumbService.isDumb(project) || !manager.isCommitted(caller.document) || !manager.isCommitted(owner.document) ||
            caller.document.modificationStamp != caller.snap.stamp || owner.document.modificationStamp != owner.snap.stamp)
            return@readAction false
        val location = manager.getPsiFile(caller.document)?.findReferenceAt(offset)?.resolved() ?: return@readAction false
        location.file == owner.file && location.range.first == name
    }
}

private class ReferenceLookup(private val files: ProjectFiles, private val limit: Int, private val active: Policy) {
    private val project = files.project
    private val changes = project.service<ProjectChanges>().version
    private val version = changes.value
    private val manager = PsiDocumentManager.getInstance(project)
    private val snapshots = mutableMapOf<VirtualFile, Target>()
    private var stale = false
    private var ambiguous = false
    private var truncated = false
    private var remaining = 6_000_000

    private suspend fun snapshot(file: VirtualFile): Target? {
        snapshots[file]?.let { return it }
        if (!files.allowed(file)) return null
        if (file.length > 800000 || remaining <= 0) { truncated = true; return null }
        val disk = try { DiskVersion.capture(file) } catch (_: ServiceProblem) {
            stale = true
            return null
        }
        val target = readAction {
            val doc = FileDocumentManager.getInstance().getDocument(file) ?: return@readAction null
            if (doc.textLength > minOf(remaining, 200000)) return@readAction null
            Target(file, doc, Snapshot(file.path, doc.modificationStamp, doc.text, 0, doc.textLength), disk, false)
        }
        if (target == null) { truncated = true; return null }
        if (!readAction { manager.isCommitted(target.document) && target.document.modificationStamp == target.snap.stamp }) {
            stale = true
            return null
        }
        remaining -= target.snap.text.length
        snapshots[file] = target
        return target
    }

    private fun outdated() = unavailable("Document changed or PSI not committed", stale = true)

    suspend fun search(file: VirtualFile, offset: Int, stamp: Long): ReferenceResult {
        val source = snapshot(file) ?: return if (stale) outdated() else unavailable("Source unavailable")
        if (stamp != source.snap.stamp || offset !in source.snap.text.indices) return outdated()
        if (codeOnly(source.snap.text, file.extension)[offset].isWhitespace())
            return unavailable("Source is not a code token", ambiguous = true)
        val declaration = readAction {
            val psi = manager.getPsiFile(source.document) ?: return@readAction null
            psi.declarationAt(offset)?.position() ?: psi.findReferenceAt(offset)?.resolved()
        } ?: return unavailable("Unresolved or ambiguous source", ambiguous = true)
        val target = snapshot(declaration.file) ?: return if (stale) outdated() else unavailable("Declaration unavailable")
        if (changes.value != version || declaration.range.isEmpty() || declaration.range.last >= target.snap.text.length)
            return outdated()
        val name = target.snap.text.substring(declaration.range)
        val site = ReferenceSite(target, files.relative(target.file), declaration.range,
            target.snap.text.take(declaration.range.first).count { it == '\n' } + 1, false, false, false)
        // Collect positions only. Privacy, file size and saved-only checks precede loading the
        // candidate documents. Each read action owns its mutable state, since the IDE may retry it.
        val positions = readAction {
            val owner = manager.getPsiFile(target.document)?.declarationAt(declaration.range.first)
                ?: return@readAction null
            val found = linkedSetOf<Position>()
            val complete = ReferencesSearch.search(owner, GlobalSearchScope.projectScope(project)).forEach(Processor { ref ->
                ProgressManager.checkCanceled()
                val peer = ref.element.containingFile?.virtualFile ?: return@Processor true
                val range = ref.absoluteRange
                if (!range.isEmpty) found.add(Position(peer, range.startOffset until range.endOffset))
                found.size < 128
            })
            found to complete
        } ?: return outdated()
        truncated = !positions.second
        val confirmed = mutableListOf<ReferenceSite>()
        for ((peer, matches) in positions.first.groupBy { it.file }.entries.sortedBy { it.key.path }) {
            currentCoroutineContext().ensureActive()
            if (changes.value != version) return outdated()
            val candidate = snapshot(peer) ?: continue
            val code = codeOnly(candidate.snap.text, peer.extension)
            val ranges = matches.mapTo(linkedSetOf()) { it.range }
            // PyCharm's search returns the import but can miss its local alias. Text only supplies
            // additional offsets. Every occurrence still needs an unambiguous PSI target.
            if (peer.extension == "py") {
                for ((original, local) in importedNames(code)) {
                    if (original != name || local == name) continue
                    currentCoroutineContext().ensureActive()
                    if (ranges.size >= 128) { truncated = true; break }
                    for (m in Regex("""(?<![.\w])${Regex.escape(local)}(?!\w)""").findAll(code)) {
                        if (ranges.size >= 128) { truncated = true; break }
                        ranges.add(m.range)
                    }
                }
            }
            val path = files.relative(peer)
            for (range in ranges.sortedBy { it.first }) {
                currentCoroutineContext().ensureActive()
                if (changes.value != version || range.first < 0 || range.last >= code.length) return outdated()
                // ReferencesSearch includes KDoc and Javadoc links. Preserve only executable tokens.
                if (range.all { code[it].isWhitespace() }) continue
                val start = code.lastIndexOf('\n', range.first) + 1
                val before = code.substring(start, range.first)
                val imported = ProjectSearch.importLine.containsMatchIn(before.trimStart())
                val method = before.trimEnd().endsWith("::")
                val call = !imported && !method && ProjectSearch.callStart.matchesAt(code, range.last + 1)
                val (resolved, line) = readAction {
                    if (candidate.document.modificationStamp != candidate.snap.stamp) return@readAction null
                    val ref = manager.getPsiFile(candidate.document)?.findReferenceAt(range.first)
                    ref?.resolved() to candidate.document.getLineNumber(range.first)
                } ?: return outdated()
                if (resolved != declaration) {
                    if (resolved == null && (call || method)) ambiguous = true
                    continue
                }
                confirmed += ReferenceSite(candidate, path, range, line + 1, call, method, imported)
                if (confirmed.size > limit) { truncated = true; break }
            }
            if (confirmed.size > limit) break
        }
        val fresh = ProjectFiles(project, files.policy, files.savedOnly)
        for (t in snapshots.values) {
            currentCoroutineContext().ensureActive()
            if (!fresh.allowed(t.file) || t.file.path != t.snap.file || t.document.modificationStamp != t.snap.stamp ||
                DiskVersion.of(t.file) != t.disk) return outdated()
        }
        if (stale || changes.value != version || project.isDisposed || project.policy() !== active) return outdated()
        val reason = when {
            ambiguous -> "Unresolved or ambiguous references omitted"
            truncated -> "Reference search limit reached"
            else -> null
        }
        return ReferenceResult(site, confirmed.take(limit), reason != null, ambiguous, false, reason)
    }
}
