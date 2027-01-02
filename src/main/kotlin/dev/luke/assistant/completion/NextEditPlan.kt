package dev.luke.assistant

import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.*
import java.time.LocalDate

internal data class NextSite(val site: ReferenceSite, val edit: CallEdit?) {
    val label get() = "${site.path}:${site.line}"
    val canPreview get() = edit?.replacement != null

    fun suggestion(allowed: () -> Boolean): Proposal {
        val part = requireNotNull(edit)
        return Proposal(listOf(FileChange(site.target, site.path,
            listOf(Part(part.start, part.end, requireNotNull(part.replacement))))), allowed)
    }
}

internal data class NextEditPlan(
    val origin: Target, val signature: SignatureEdit, val sites: List<NextSite>,
    val revision: Long, val roots: Long, val policy: Policy, val config: Config, val limited: Boolean
) {
    fun current(project: Project) = !project.isDisposed && project.policy() == policy &&
        settings().let { it.enabled && it.nextEdits && it.canSendCode() && it.target(false) == config.target(false) &&
                it.fillTokenLimit == config.fillTokenLimit } &&
        project.service<ProjectChanges>().version.value == revision && !DumbService.isDumb(project) &&
        ProjectRootModificationTracker.getInstance(project).modificationCount == roots

    fun allowed(project: Project, site: NextSite): Boolean {
        if (!current(project)) return false
        val privacy = Privacy(java.nio.file.Path.of(project.basePath ?: return false), policy.exclusions)
        return listOf(origin, site.site.target).all {
            it.file.isValid && privacy.allows(it.file.toNioPath()) && it.valid(project)
        }
    }

    val fingerprint: List<Byte> by lazy {
        keyFingerprint(listOf(origin.snap.file, signature.before, origin.snap.text).joinToString("\u0000"))
    }

    // An explicit manual change at the suggested site can continue the sequence. Only keep the
    // original caller set after verifying that the updated call still resolves to this declaration.
    suspend fun following(files: ProjectFiles, target: Target, version: Long): NextEditPlan? {
        val head = sites.first()
        val part = head.edit ?: return null
        val reference = head.site
        val before = reference.target.snap.text
        if (target.file != reference.target.file || sites.size < 2) return null
        if (!head.canPreview || part.preview(before) != target.snap.text) return null
        val updatedOrigin = if (target.file == origin.file) target else origin
        val delta = target.snap.text.length - before.length
        val updatedSignature = if (target.file == origin.file && part.end <= signature.after.start) {
            val at = signature.after.start + delta
            val header = CallableHeader.at(target.snap.text, target.file.extension.orEmpty(), at) ?: return null
            signature.copy(after = header)
        } else signature
        if (!files.resolvesTo(target, reference.range.first, updatedOrigin, updatedSignature.after.start)) return null
        val rest = sites.drop(1).map { other ->
            val site = other.site
            if (site.target.file != target.file) return@map other
            val shift = if (site.range.first >= part.end) delta else 0
            val range = site.range.first + shift..site.range.last + shift
            val updated = site.copy(target = target, range = range)
            val edit = if (site.invocation) signature.atCall(target.snap.text, range, target.file.extension.orEmpty()) else null
            NextSite(updated, edit)
        }
        return copy(origin = updatedOrigin, signature = updatedSignature, sites = rest, revision = version)
    }

    suspend fun infer(project: Project, editor: Editor, dispatch: suspend () -> Boolean): NextSite? {
        val top = sites.first()
        val edit = top.edit ?: return null
        if (limited || edit.options.isEmpty() || config.fillTokenLimit !in Context.fillLimits) return null
        val endpoint = config.target(false)
        if (endpoint.model.isBlank()) return null
        val key = Keys.read(endpoint)
        val dayUsage = service<PredictionUsage>()
        var day: LocalDate? = null
        var dispatched = false
        var price: Tariff? = null
        var started = 0L
        suspend fun active() = !editor.isDisposed && !project.service<InlineState>().busy(editor) &&
            readAction { allowed(project, top) } && Keys.read(endpoint) == key
        fun record(usage: Usage?, charge: Charge?) {
            val whenSent = day ?: return
            val amount = charge ?: usage?.let {
                config.priceFor(endpoint)?.rates()?.estimate(it)?.let { cost -> Charge(cost, endpoint.currency, "手动") }
                    ?: (price ?: officialTariff(endpoint))?.estimate(it, started)
            }
            dayUsage.record(whenSent, amount)
        }
        if (!active()) return null
        val response = try {
            Client.stream(endpoint, key, fill = fill(top, edit), onDispatched = { dispatched = true }, beforeDispatch = { info ->
                if (info?.publicCatalog == true || info?.canFill == false || !active() || !dispatch()) throw CancellationException()
                val today = LocalDate.now()
                currentCoroutineContext().ensureActive()
                if (!dayUsage.claim(today)) throw CancellationException()
                day = today
                started = System.currentTimeMillis()
                price = info?.tariff
            })
        } catch (e: ServiceProblem) {
            if (dispatched) record(e.usage, e.reported)
            throw e
        } finally {
            if (!dispatched) day?.let(dayUsage::releaseUnsent)
        }
        record(response.usage, response.reported)
        if (!response.finished || !active()) return null
        return edit.complete(response.text.trim())?.let { top.copy(edit = it) }
    }

    private fun fill(top: NextSite, edit: CallEdit): Infill {
        val entry = top.site
        val marker = if (entry.target.file.extension == "py") "#" else "//"
        val header = signature.after
        val prefix = buildString {
            append(marker).append(" ").append(origin.snap.text.substring(header.start, header.end + 1)).append('\n')
            append(marker).append(" Insert one identifier from: ").append(edit.options.joinToString(", ")).append('\n')
            append(entry.target.snap.text.substring(entry.range.first, edit.start)).append(edit.separator)
        }
        return Infill(prefix, ")", minOf(64, config.fillTokenLimit))
    }
}

internal fun SignatureEdit.candidates(
    original: List<ReferenceSite>, origin: Target, recent: List<VirtualFile>, trusted: Boolean
): List<NextSite> {
    val diff = after.end - before.end
    val candidates = original.mapNotNull { old ->
        if (!old.invocation && !old.methodReference) return@mapNotNull null
        val site = if (old.target.file != origin.file) old else {
            val shift = if (old.range.first > before.end) diff else 0
            val range = (old.range.first + shift)..(old.range.last + shift)
            if (range.first < 0 || range.last >= origin.snap.text.length) return@mapNotNull null
            old.copy(target = origin, range = range, line = origin.snap.text.take(range.first).count { it == '\n' } + 1)
        }
        val call = if (site.invocation) atCall(site.target.snap.text, site.range, site.target.file.extension.orEmpty())
            ?: return@mapNotNull null else null
        NextSite(site, call.takeIf { trusted })
    }
    return candidates.sortedWith(compareBy<NextSite>(
        { it.site.methodReference }, { it.site.path.contains("test", true) },
        { recent.indexOf(it.site.target.file).takeIf { idx -> idx >= 0 } ?: Int.MAX_VALUE },
        { !it.canPreview }, { it.site.path }, { it.site.range.first }
    ))
}
