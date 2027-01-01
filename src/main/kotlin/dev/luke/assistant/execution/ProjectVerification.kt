package dev.luke.assistant

import com.intellij.execution.RunManager
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemRunConfiguration
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.Path

internal data class TestSuggestion(val command: RunCommand?, val origin: String)

internal fun matchingGradleTask(suggestion: RunCommand, name: String): Boolean =
    name == suggestion.gradleTask || ":$name" == suggestion.gradleTask

private data class DirtyFile(val file: VirtualFile, val doc: Document, val stamp: Long, val path: String)
private fun VirtualFile.encoded(text: String): ByteArray {
    if (!charset.newEncoder().canEncode(text)) throw ServiceProblem("文档编码无法表示修改内容。")
    val content = if (detectedLineSeparator == "\r\n") text.replace("\n", "\r\n") else text
    val bytes = content.toByteArray(charset)
    val prefix = bom
    return if (prefix == null || bytes.take(prefix.size) == prefix.toList()) bytes else prefix + bytes
}

@Service(Service.Level.PROJECT)
internal class ProjectVerification(private val project: Project) : Disposable {
    private val cache = Path.of(PathManager.getSystemPath(), "codetwill-runs")
    private val runner = VerificationRunner(cache)
    fun revoke() = runner.revoke()
    override fun dispose() = revoke()
    fun residuals() = RunDirectory.leftovers(cache)

    private suspend fun indexed(files: ProjectFiles) = readAction {
        val paths = hashSetOf<String>()
        if (!ProjectFileIndex.getInstance(project).iterateContent { file ->
                if (file.isInLocalFileSystem && !file.isDirectory && file.toNioPath().startsWith(files.root))
                    paths += files.relative(file)
                paths.size <= 40_000
            }) throw ServiceProblem("项目文件过多，请缩小验证范围。")
        paths
    }

    private suspend fun dirty(files: ProjectFiles): List<DirtyFile> {
        val unsaved = readAction {
            val manager = FileDocumentManager.getInstance()
            manager.unsavedDocuments.mapNotNull { doc ->
                val file = manager.getFile(doc) ?: return@mapNotNull null
                if (!file.isInLocalFileSystem || !file.toNioPath().startsWith(files.root)) null
                else DirtyFile(file, doc, doc.modificationStamp, files.relative(file))
            }
        }
        return unsaved.filter { files.inProject(it.file) }
    }

    suspend fun suggest(proposal: Proposal): TestSuggestion = withContext(Dispatchers.IO) {
        val files = ProjectFiles(project, project.policy())
        if (!files.policy.enabled || !TrustedProjects.isProjectTrusted(project))
            return@withContext TestSuggestion(null, "安全模式下无法运行验证")
        val privacy = Privacy(files.root, files.policy.exclusions)
        val changed = proposal.files.filter { it.pending.isNotEmpty() || it.parts.any { p -> p.decision == Decision.ACCEPTED } }
        val paths = indexed(files).filterTo(hashSetOf()) { path ->
            val name = path.substringAfterLast('/')
            (name.endsWith(".py") || name in setOf("gradlew", "gradle-wrapper.properties", "mvnw", "pom.xml",
                "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts", "pytest.ini",
                "AndroidManifest.xml")) && privacy.allows(files.root.resolve(path))
        }
        for (change in changed) {
            paths.remove(change.path)
            if (change.op != Operation.DELETE) paths.add(change.destination)
        }
        val installed = localGradle(files)
        if (installed != null) paths.remove("gradlew")
        val affected = changed.flatMap { listOf(it.path, it.destination) }.filter { it.isNotBlank() }.distinct()
        val command = selectChecks(paths, affected)
        val configuration = selectedTest(files.root, command)
        if (configuration?.command != null) return@withContext configuration
        TestSuggestion(command, when {
            command == null -> "未找到可安全映射的测试任务"
            configuration != null -> "当前 IDE 配置无法直接映射，建议使用工程测试命令"
            else -> "根据项目结构和受影响模块建议"
        })
    }

    private suspend fun selectedTest(root: Path, suggestion: RunCommand?): TestSuggestion? = withContext(Dispatchers.EDT) {
        val selected = RunManager.getInstance(project).selectedConfiguration ?: return@withContext null
        val unsupported = TestSuggestion(null, "当前运行配置不能完整映射")
        val task = (selected.configuration as? ExternalSystemRunConfiguration)?.settings ?: return@withContext unsupported
        val name = task.taskNames.singleOrNull() ?: return@withContext unsupported
        if (suggestion?.kind != CheckKind.GRADLE || !matchingGradleTask(suggestion, name) ||
            task.externalSystemIdString != "GRADLE" || task.externalProjectPath != root.toString() ||
            !task.scriptParameters.isNullOrBlank() || !task.vmOptions.isNullOrBlank() || task.env.isNotEmpty())
            return@withContext unsupported
        TestSuggestion(suggestion, "IDE 选择的 Gradle 任务与受影响模块一致（独立运行，不执行配置钩子）")
    }

    private fun localGradle(files: ProjectFiles): Path? {
        val path = files.root.resolve("gradle/wrapper/gradle-wrapper.properties")
        if (!Privacy(files.root, files.policy.exclusions).allows(path) || Files.size(path) > 8192) return null
        val url = Files.readAllLines(path).singleOrNull { it.startsWith("distributionUrl=") }
            ?.substringAfter('=')?.replace("\\:", ":") ?: return null
        return cachedGradle(url, Path.of(System.getProperty("user.home"), ".gradle/wrapper/dists"))
    }

    private suspend fun toolchain() = readAction {
        val sdk = ProjectRootManager.getInstance(project).projectSdk
        val home = sdk?.homePath?.let(Path::of)?.takeIf { it.isAbsolute }
        when {
            home == null -> RunTools()
            sdk.sdkType.name.contains("Python", true) -> RunTools(python = home)
            sdk.sdkType.name == "JavaSDK" -> RunTools(jdk = home)
            else -> RunTools()
        }
    }

    private suspend fun save(
        root: ProjectFiles, files: List<DirtyFile>, confirm: suspend (List<String>) -> Boolean, allowed: () -> Boolean
    ): Boolean {
        val versions = files.associateWith { DiskVersion.capture(it.file) }
        if (!confirm(files.map { it.path }) || !allowed()) return false
        val current = ProjectFiles(project, project.policy())
        if (current.root != root.root || dirty(current).toSet() != versions.keys ||
            versions.any { (item, disk) -> DiskVersion.of(item.file) != disk }) return false
        return withContext(Dispatchers.EDT) {
            val manager = FileDocumentManager.getInstance()
            if (!allowed()) return@withContext false
            val index = ProjectFileIndex.getInstance(project)
            if (versions.any { (item, disk) ->
                    val file = item.file
                    !file.isValid || !file.isWritable || !index.isInContent(file) ||
                        file.toNioPath() != root.root.resolve(item.path) || manager.getFile(item.doc) != file ||
                        item.doc.modificationStamp != item.stamp || !manager.isDocumentUnsaved(item.doc) ||
                        file.length != disk.bytes || file.timeStamp != disk.modified.toMillis()
                }) return@withContext false
            files.forEach { manager.saveDocument(it.doc) }
            files.none { manager.isDocumentUnsaved(it.doc) }
        }
    }

    suspend fun verify(
        command: RunCommand, site: RunSite, proposal: Proposal? = null,
        confirmSave: suspend (List<String>) -> Boolean = { false },
        authorize: suspend (RunPreview) -> RunApproval
    ): CheckResult = withContext(Dispatchers.IO) {
        val policy = project.policy().copy()
        val rootPath = project.basePath?.let(Path::of) ?: return@withContext CheckResult(CheckState.UNTRUSTED)
        fun allowed() = !project.isDisposed && policy.enabled && project.policy() == policy &&
            TrustedProjects.isProjectTrusted(project) &&
            Files.notExists(rootPath.resolve(".noai"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
        if (!allowed()) return@withContext CheckResult(CheckState.UNTRUSTED)
        if (site == RunSite.CURRENT) {
            if (proposal != null && (proposal.count > 0 || proposal.accepted == 0))
                return@withContext CheckResult(CheckState.NOT_RUN, diagnostic = "请先完成审阅并采纳需要验证的修改。")
            val root = ProjectFiles(project, policy)
            if (proposal != null && !readAction {
                    proposal.active && proposal.files.all { change ->
                        if (change.op == Operation.DELETE || change.parts.none { it.decision == Decision.ACCEPTED }) true
                        else {
                            val file = LocalFileSystem.getInstance().findFileByNioFile(root.root.resolve(change.destination))
                            val doc = file?.let { FileDocumentManager.getInstance().getCachedDocument(it) }
                            file != null && (doc == null || doc.text == change.content())
                        }
                    }
                }) return@withContext CheckResult(CheckState.STALE)
            val unsaved = dirty(root)
            if (unsaved.isNotEmpty()) {
                val saved = try {
                    save(root, unsaved, confirmSave, ::allowed)
                } catch (_: java.io.IOException) {
                    false
                } catch (_: ServiceProblem) {
                    false
                }
                if (!saved) return@withContext CheckResult(CheckState.NOT_RUN,
                    diagnostic = "未同意保存或文件状态已改变，请重新核对保存清单。")
            }
        }
        suspend fun environment(): RunTools {
            val sdk = toolchain()
            return if (command.program == "gradle") sdk.copy(gradle = localGradle(ProjectFiles(project, policy))) else sdk
        }
        val tools = environment()
        runner.run(command, site, {
            if (environment() != tools) throw ServiceProblem("项目工具链已变化，请重新确认命令。")
            capture(ProjectFiles(project, policy), proposal, site)
        }, ::allowed, tools, authorize)
    }

    private suspend fun capture(files: ProjectFiles, proposal: Proposal?, site: RunSite): ProjectImage {
        val pending = dirty(files)
        val buffers = readAction {
            pending.associate { file ->
                if (file.doc.modificationStamp != file.stamp) throw ServiceProblem("文档已变化，请重新验证。")
                file.path to file.file.encoded(file.doc.text)
            }
        }
        val visible = indexed(files)
        val changes = linkedMapOf<String, ByteArray?>()
        val moves = mutableMapOf<String, String>()
        if (proposal != null) {
            if (!proposal.active) throw ServiceProblem("提案已失效，请重新生成。")
            val privacy = Privacy(files.root, files.policy.exclusions)
            for (change in proposal.files) {
                if (site == RunSite.CURRENT) {
                    if (change.parts.none { it.decision == Decision.ACCEPTED }) continue
                    val original = files.root.resolve(change.path)
                    val dest = files.root.resolve(change.destination)
                    if (change.op != Operation.MODIFY && change.op != Operation.CREATE &&
                        !Files.notExists(original, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                        throw ServiceProblem("已采纳的路径发生变化。")
                    if (change.op != Operation.DELETE && (!privacy.allows(dest) || change.destination !in visible ||
                            Files.size(dest) > 2_000_000 ||
                            Files.readString(dest, change.target?.file?.charset ?: Charsets.UTF_8)
                                .removePrefix("\uFEFF").replace("\r\n", "\n") != change.content()))
                        throw ServiceProblem("已采纳的文件发生变化，请重新核对。")
                    continue
                }
                if (change.pending.isEmpty()) continue
                val target = change.target
                if (target != null) {
                    readAction { target.conflict(project, change.stamp, change.content()) }
                        ?.let { throw ServiceProblem(it) }
                    if (change.path !in visible) throw ServiceProblem("验证文件不在当前项目中。")
                }
                if (change.op != Operation.MODIFY && change.op != Operation.DELETE &&
                    !readAction { destination(project, privacy, change.destination) })
                    throw ServiceProblem("验证目标路径已变化。")
                if (change.op == Operation.MOVE || change.op == Operation.RENAME) moves[change.path] = change.destination
                if (change.op != Operation.MODIFY && change.op != Operation.CREATE) changes[change.path] = null
                if (change.op != Operation.DELETE) {
                    val text = change.content(change.pending)
                    changes[change.destination] = target?.file?.encoded(text) ?: text.toByteArray()
                }
            }
        }
        val real = files.root.toRealPath()
        val job = currentCoroutineContext()
        return ProjectImage.capture(real, files.policy.exclusions, buffers, changes, moves, included = {
            real.relativize(it).joinToString("/") in visible
        }, checkActive = { job.ensureActive() })
    }
}
