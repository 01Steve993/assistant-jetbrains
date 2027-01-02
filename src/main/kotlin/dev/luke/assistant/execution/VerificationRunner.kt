package dev.luke.assistant

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PtyCommandLine
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.SystemInfo
import kotlinx.coroutines.*
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.TimeUnit

internal data class RunTools(val jdk: Path? = null, val python: Path? = null, val gradle: Path? = null)

internal data class RunPreview(
    val command: RunCommand, val site: RunSite, val executable: Path, val directory: Path,
    val version: String, val reusable: Boolean, val files: Int, val javaHome: String, val scope: VerificationScope,
    val candidate: Proposal? = null
)

private class SnapshotTimeout : Exception()

private fun nowMs() = System.nanoTime() / 1_000_000L

private fun programFile(command: RunCommand, cwd: Path, path: String, tools: RunTools): Path? {
    val preferred = when (command.program) {
        "python", "python3" -> tools.python
        "gradle" -> tools.gradle
        else -> null
    }
    if (preferred != null) return preferred.takeIf { it.isAbsolute && Files.isRegularFile(it) && Files.isExecutable(it) }
    if (command.program.startsWith("./")) {
        val file = cwd.resolve(command.program).normalize()
        return file.takeIf { Files.isRegularFile(it, NOFOLLOW_LINKS) && Files.isExecutable(it) && it.toRealPath() == it }
    }
    return path.split(java.io.File.pathSeparator).asSequence().filter { it.isNotBlank() }.map { Path.of(it) }
        .filter { it.isAbsolute }.map { it.resolve(command.program) }
        .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }?.toRealPath()
}

private fun executableVersion(path: Path): String {
    val info = Files.readAttributes(path.toRealPath(), java.nio.file.attribute.BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    return "${info.fileKey()}:${info.size()}:${info.lastModifiedTime()}"
}

private fun InputStream.tail(): String {
    val buffer = ByteArray(8192)
    val output = StringBuilder()
    while (true) {
        val n = read(buffer)
        if (n <= 0) break
        output.append(String(buffer, 0, n, Charsets.UTF_8))
        if (output.length > 32768) output.delete(0, output.length - 16384)
    }
    return output.takeLast(16384).toString()
}

/** A per-project, in-memory grant can be revoked even while an approval dialog is open. */
internal class VerificationRunner(private val cache: Path, private val timeoutMs: Long = 180_000) {
    private val grants = mutableSetOf<String>()
    @Volatile private var generation = 0

    @Synchronized fun revoke() {
        generation++
        grants.clear()
    }

    suspend fun run(
        command: RunCommand, site: RunSite, capture: suspend () -> ProjectImage, trusted: () -> Boolean,
        tools: RunTools = RunTools(), allowReuse: Boolean = true, authorize: suspend (RunPreview) -> RunApproval
    ): CheckResult = withContext(Dispatchers.IO) {
        val epoch = generation
        fun permitted() = trusted() && epoch == generation
        if (!permitted()) return@withContext CheckResult(CheckState.UNTRUSTED)
        suspend fun snapshot() = withTimeoutOrNull(timeoutMs) { capture() } ?: throw SnapshotTimeout()
        try {
            val image = snapshot()
            val context = currentCoroutineContext()
            context.ensureActive()
            val scope = if (!image.scope.partial && command.kind in setOf(CheckKind.GRADLE, CheckKind.COMPILE))
                image.scope.copy(tasks = command.gradleTasks) else image.scope
            if (scope.partial && (site != RunSite.COPY || command.cwd != "." || command.gradleTasks != scope.tasks ||
                    command.kind !in setOf(CheckKind.GRADLE, CheckKind.COMPILE)))
                return@withContext CheckResult(CheckState.UNAVAILABLE, diagnostic = "模块副本与执行任务或验证位置不匹配。")
            if (site == RunSite.CURRENT && image.modified)
                return@withContext CheckResult(CheckState.UNAVAILABLE, diagnostic = "请先采纳并保存待验证文件。")
            RunDirectory(cache).use { lease ->
                val work = if (site == RunSite.CURRENT) image.root else lease.dir.resolve("project").also { copy ->
                    image.writeTo(copy) { context.ensureActive() }
                }
                val cwd = work.resolve(command.cwd).normalize()
                if (!cwd.startsWith(work) || !Files.isDirectory(cwd, NOFOLLOW_LINKS) || cwd.toRealPath() != cwd)
                    return@withContext CheckResult(CheckState.UNAVAILABLE, diagnostic = "工作目录不存在或不能安全访问。")
                val javaHome = tools.jdk?.toString() ?: System.getProperty("java.home")
                val path = listOf(Path.of(javaHome, "bin").toString(), "/usr/bin", "/bin", "/opt/homebrew/bin", "/usr/local/bin")
                    .joinToString(java.io.File.pathSeparator)
                val program = programFile(command, cwd, path, tools)
                    ?: return@withContext CheckResult(CheckState.UNAVAILABLE, diagnostic = "找不到可执行程序，请检查项目工具链。")
                if (lease.dir.toString().any { it == '"' || it.isISOControl() })
                    return@withContext CheckResult(CheckState.UNAVAILABLE, diagnostic = "临时目录不适合工具链参数。")
                val env = mapOf("PATH" to path, "JAVA_HOME" to javaHome, "HOME" to lease.dir.toString(),
                    "TMPDIR" to lease.dir.toString(), "GRADLE_USER_HOME" to lease.dir.resolve(".gradle").toString(),
                    "JAVA_TOOL_OPTIONS" to "-Duser.home=\"${lease.dir}\"",
                    "LANG" to "en_US.UTF-8", "PYTHONDONTWRITEBYTECODE" to "1", "PYTHONNOUSERSITE" to "1")
                val reusable = allowReuse && command.repeatableTest && site == RunSite.COPY && tools.python == null
                fun key() = fingerprint(image.version, command.program, *command.args.toTypedArray(),
                    site.name, command.cwd, program.toString(), executableVersion(program), path)
                val version = key()
                if (!permitted()) return@withContext CheckResult(CheckState.UNTRUSTED, scope = scope)
                val start = nowMs()
                val approval = if (reusable && synchronized(this@VerificationRunner) { version in grants }) RunApproval.ONCE
                    else authorize(RunPreview(command, site, program, cwd, version, reusable, image.size, javaHome, scope))
                val waited = nowMs() - start
                currentCoroutineContext().ensureActive()
                if (approval == RunApproval.DENY || (approval == RunApproval.SESSION && !reusable))
                    return@withContext CheckResult(CheckState.DENIED, approvalMs = waited, scope = scope)
                if (!permitted()) return@withContext CheckResult(CheckState.UNTRUSTED, approvalMs = waited, scope = scope)
                suspend fun current(beforeRun: Boolean) = snapshot().version == image.version && cwd.toRealPath() == cwd &&
                    programFile(command, cwd, path, tools) == program && key() == version &&
                    (site == RunSite.CURRENT || image.matches(work, beforeRun) { context.ensureActive() })
                if (!current(true)) return@withContext CheckResult(CheckState.STALE, approvalMs = waited, scope = scope)
                val reports = if (command.kind == CheckKind.GRADLE || command.kind == CheckKind.MAVEN)
                    TestReports.before(cwd, command) { context.ensureActive() } else null
                val line = GeneralCommandLine(program.toString()).withWorkingDirectory(cwd)
                    .withParameters(command.args).withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.NONE)
                    .withEnvironment(env)
                val builder = line.toProcessBuilder()
                if (builder.command() != listOf(program.toString()) + command.args || builder.directory()?.toPath() != cwd)
                    return@withContext CheckResult(CheckState.STALE, approvalMs = waited, scope = scope)
                builder.environment().apply { clear(); putAll(env) }
                currentCoroutineContext().ensureActive()
                if (!permitted()) return@withContext CheckResult(CheckState.UNTRUSTED, approvalMs = waited, scope = scope)
                if (approval == RunApproval.SESSION) synchronized(this@VerificationRunner) {
                    if (epoch == generation) grants.add(version)
                }
                val began = nowMs()
                val result = execute(line, builder, command, reports, scope.partial, ::permitted)
                val valid = if (result.state == CheckState.CANCELLED || result.state == CheckState.TIMEOUT || current(false)) result
                    else CheckResult(CheckState.STALE, exitCode = result.exitCode)
                val issues = if (valid.state == CheckState.FAILED)
                    image.locations(work, cwd, valid.output) else emptyList()
                valid.copy(version = version, scope = scope, elapsedMs = nowMs() - began, approvalMs = waited,
                    diagnostic = (listOf(valid.diagnostic) + issues).filter { it.isNotEmpty() }.joinToString(" · "))
            }
        } catch (_: SnapshotTimeout) {
            CheckResult(CheckState.TIMEOUT, diagnostic = "准备或核对工程快照超时，无法确认验证结果。")
        } catch (e: ServiceProblem) {
            CheckResult(CheckState.UNAVAILABLE, diagnostic = e.message.orEmpty())
        } catch (_: ExecutionException) {
            CheckResult(CheckState.UNAVAILABLE, diagnostic = "程序无法启动，请检查可执行文件和权限。")
        } catch (_: IOException) {
            CheckResult(CheckState.UNAVAILABLE, diagnostic = "文件或进程访问失败，请检查磁盘、目录权限与副本残留。")
        }
    }

    private suspend fun execute(
        line: GeneralCommandLine, builder: ProcessBuilder, command: RunCommand,
        reports: TestReports?, scoped: Boolean, permitted: () -> Boolean
    ): CheckResult = coroutineScope {
        val started = nowMs()
        // The IDE's Unix console gives the launcher its own process group. An ordinary
        // descendants() snapshot cannot catch a worker whose parent has already exited.
        val grouped = SystemInfo.isUnix && ApplicationManager.getApplication() != null
        val process = if (grouped) PtyCommandLine(line).withConsoleMode(true).withInitialColumns(180)
            .createProcess() else builder.start()
        val pid = process.pid()
        val parent = ProcessHandle.of(pid).orElse(null)
        val children = mutableSetOf<ProcessHandle>()
        var stopped: CheckState? = null
        val out = async { process.inputStream.tail() }
        val err = async { process.errorStream.tail() }
        try {
            if (!grouped) process.outputStream.close()
            while (process.isAlive) {
                currentCoroutineContext().ensureActive()
                parent?.descendants()?.use { stream -> stream.forEach(children::add) }
                stopped = when {
                    !permitted() -> CheckState.CANCELLED
                    nowMs() - started >= timeoutMs -> CheckState.TIMEOUT
                    else -> null
                }
                if (stopped != null) break
                delay(25)
            }
        } finally {
            parent?.descendants()?.use { stream -> stream.forEach(children::add) }
            // The Unix console's Process targets its group even after the launcher exits.
            if (grouped && pid > 1) process.destroyForcibly()
            children.filter { it.isAlive }.forEach { it.destroyForcibly() }
            if (process.isAlive && !process.waitFor(200, TimeUnit.MILLISECONDS)) process.destroyForcibly()
            withContext(NonCancellable) {
                try {
                    val stoppedAll = withTimeoutOrNull(2000) {
                        while (process.isAlive || children.any { it.isAlive }) delay(20)
                        joinAll(out, err)
                        true
                    }
                    if (stoppedAll == null) throw IOException("无法确认进程树已停止。")
                } finally {
                    process.inputStream.close()
                    process.errorStream.close()
                    if (grouped) process.outputStream.close()
                }
            }
        }
        if (stopped != null) return@coroutineScope CheckResult(stopped)
        verificationEvidence(command, process.exitValue(), out.await(), err.await(), reports?.changed(), scoped)
    }
}

/** Use only a unique, already installed distribution matching the project's official wrapper URL. */
internal fun cachedGradle(url: String, dists: Path): Path? {
    val match = Regex("""https://(?:services|downloads)\.gradle\.org/distributions/gradle-(\d+(?:\.\d+){1,2})-(bin|all)\.zip""")
        .matchEntire(url) ?: return null
    val name = "gradle-${match.groupValues[1]}"
    val dist = "$name-${match.groupValues[2]}"
    val root = dists.resolve(dist)
    if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return null
    return Files.newDirectoryStream(root).use { dirs ->
        dirs.mapNotNull { folder ->
            val tool = folder.resolve("$name/bin/gradle")
            if (Files.isRegularFile(folder.resolve("$dist.zip.ok"), NOFOLLOW_LINKS) && Files.isRegularFile(tool, NOFOLLOW_LINKS)
                && Files.isExecutable(tool) && tool.toRealPath() == tool) tool else null
        }.singleOrNull()
    }
}
