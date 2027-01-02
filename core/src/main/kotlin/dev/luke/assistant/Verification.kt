package dev.luke.assistant

enum class RunSite(val label: String) { COPY("临时副本"), CURRENT("当前工程") }
enum class RunApproval { DENY, ONCE, SESSION }
enum class CheckState(val label: String) {
    NOT_RUN("尚未验证"), DENIED("已拒绝执行"), UNTRUSTED("项目不可信"), STALE("验证已过期"),
    UNAVAILABLE("环境不可用"), CANCELLED("已停止"), TIMEOUT("执行超时"), FAILED("执行失败"),
    NO_TESTS("没有运行测试"), COMPLETED("命令已完成"), COMPILED("仅编译通过"), PASSED("测试通过")
}

enum class CheckKind { UNITTEST, PYTEST, GRADLE, MAVEN, COMPILE, TERMINAL }

/** Tokens, never a shell fragment. Only exact, recognized invocations can supply test evidence. */
class RunCommand(val program: String, args: List<String>, val cwd: String = ".") {
    val args: List<String> = java.util.List.copyOf(args)

    init {
        require(program.matches(Regex("""(?:\./)?[A-Za-z0-9_][\w.+-]{0,79}""")))
        require(cwd == "." || cwd.length <= 300 && cwd.split('/').all { it.matches(Regex("""[\p{L}\d_][\p{L}\d_. -]*""")) && it == it.trim() })
        require(args.size <= 40 && args.sumOf { it.length } <= 2000)
        require(args.all { arg ->
            arg.length in 1..512 && !arg.startsWith("/") && !arg.contains("..") && !arg.contains("=/") &&
                arg.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() || it in "\\`$;&|<>~" } &&
                !Regex("""(?i)(?:password|access[_-]?token|api[_-]?key|authorization|bearer |sk-[a-z0-9]{6})""").containsMatchIn(arg)
        })
    }

    val gradleTasks = args.filterNot { it in gradleFlags }
        .takeIf { program in setOf("gradle", "gradlew", "./gradlew") }.orEmpty()
    val gradleTask = gradleTasks.singleOrNull()
    private val mavenTask = args.filterNot { it in setOf("-o", "--offline", "-B", "--batch-mode") }.singleOrNull()
        ?.takeIf { program in setOf("mvn", "mvnw", "./mvnw") }
    val kind: CheckKind = when {
        program in listOf("python", "python3") && args.take(2) == listOf("-m", "unittest") &&
            args.drop(2).all { it.matches(Regex("""[\w./-]+""")) } -> CheckKind.UNITTEST
        program in listOf("python", "python3") && args.take(2) == listOf("-m", "pytest") &&
            args.drop(2).all { it.matches(Regex("""[\w./:-]+""")) } -> CheckKind.PYTEST
        program == "pytest" && args.all { it.matches(Regex("""[\w./:-]+""")) } -> CheckKind.PYTEST
        gradleTasks.isNotEmpty() && gradleTasks.distinct().size == gradleTasks.size &&
            gradleTasks.all { gradleTestTask.matches(it) && (gradleTasks.size == 1 || it.startsWith(':')) } ->
            CheckKind.GRADLE
        mavenTask == "test" -> CheckKind.MAVEN
        mavenTask == "compile" || gradleTask?.matches(
            Regex(""":?(?:[\w.-]+:)*(?:classes|compile\w*(?:Java|Kotlin))""")
        ) == true -> CheckKind.COMPILE
        else -> CheckKind.TERMINAL
    }

    // Project scripts, custom arguments and external side effects always require fresh approval.
    val repeatableTest = !program.startsWith("./") && when (kind) {
        CheckKind.UNITTEST -> args == listOf("-m", "unittest", "discover")
        CheckKind.PYTEST -> args == listOf("-m", "pytest", "-q") || args == listOf("-q")
        else -> false
    }
    val sensitive get() = !repeatableTest
    fun display() = (listOf(program) + args).joinToString(" ") {
        if (it.all { c -> c.isLetterOrDigit() || c in "-_./:" }) it else "\"" + it.replace("\"", "\\\"") + "\""
    }
}

/** What was available to the command. Dependency sources alone do not establish test coverage. */
data class VerificationScope(
    val files: Int, val bytes: Long, val tasks: List<String> = emptyList(),
    val modules: List<String> = emptyList(), val omitted: List<String> = emptyList()
) {
    val partial get() = omitted.isNotEmpty()
    val details: String get() = buildString {
        append(if (partial) "模块副本" else "项目快照（允许范围）")
        append(" · $files 个文件 · $bytes 字节")
        if (tasks.isNotEmpty()) append("\n任务  ").append(tasks.joinToString())
        if (partial) {
            append("\n包含源码  ").append(modules.joinToString())
            append("\n未覆盖  ").append(omitted.joinToString())
            append("\n仅验证所列任务，依赖模块和整个工程的测试未必运行。")
        }
    }
}

data class CheckResult(
    val state: CheckState, val tests: Int? = null, val exitCode: Int? = null, val version: String? = null,
    val diagnostic: String = "", val output: String = "", val elapsedMs: Long = 0, val approvalMs: Long = 0,
    val scope: VerificationScope? = null
) {
    val summary: String get() = listOfNotNull(state.label, tests?.let { "$it 项测试" },
        scope?.takeIf { it.partial }?.let { "仅所选模块任务" },
        exitCode?.takeIf { it != 0 }?.let { "退出码 $it" }).joinToString(" · ")
}


private val gradleTestTask = Regex(""":?(?:[\w.-]+:)*test(?:[A-Z]\w*UnitTest)?""")
private val gradleFlags = listOf("--offline", "--no-daemon", "--console=plain", "--rerun-tasks", "--no-build-cache")

fun gradleTest(wrapper: Boolean, task: String, cwd: String = ".") =
    RunCommand(if (wrapper) "./gradlew" else "gradle", gradleFlags + task, cwd)

private fun moduleTask(name: String, paths: Set<String>): String {
    val test = if ("$name/src/main/AndroidManifest.xml" in paths) "testDebugUnitTest" else "test"
    return ":${name.replace('/', ':')}:$test"
}

/** An explicit test task per affected module with test sources. The snapshot planner must still
 * establish that the other changed modules are dependencies of these tasks. */
fun gradleModuleTests(paths: Set<String>, changed: List<String>): RunCommand? {
    val modules = changed.mapTo(sortedSetOf()) { it.substringBefore("/src/", "") }
    if (modules.any { name -> !name.matches(Regex("""[\w./-]+""")) ||
            "$name/build.gradle" !in paths && "$name/build.gradle.kts" !in paths }) return null
    val tests = paths.mapNotNullTo(hashSetOf()) { path ->
        path.substringBefore("/src/test/").takeIf { "/src/test/" in path }
    }
    val tasks = modules.filter { it in tests }.map { moduleTask(it, paths) }
    if (tasks.isEmpty()) return null
    return try {
        RunCommand(if ("gradlew" in paths) "./gradlew" else "gradle", gradleFlags + tasks)
    } catch (_: IllegalArgumentException) { null }
}

/** Prefer a test task for the affected module. A detected command is a suggestion, never authorization. */
fun selectChecks(paths: Set<String>, changed: List<String>): RunCommand? {
    val python = changed.any { it.endsWith(".py") }
    val jvm = changed.any { it.endsWith(".kt") || it.endsWith(".java") || it.endsWith(".kts") }
    if (python && jvm) return null
    if (!jvm) {
        if ("pytest.ini" in paths || paths.any { it.substringAfterLast('/') == "conftest.py" }) {
            return RunCommand("python3", listOf("-m", "pytest", "-q"))
        }
        val tests = paths.filter {
            val name = it.substringAfterLast('/')
            name.endsWith(".py") && (name.startsWith("test") || name.endsWith("_test.py"))
        }
        if (tests.isNotEmpty()) {
            val folders = tests.map { it.substringBeforeLast('/', ".") }.distinct()
            val touched = changed.map { it.substringBeforeLast('/', ".") }.distinct()
            val folder = folders.singleOrNull() ?: touched.singleOrNull()?.takeIf { it in folders }
            val discover = listOf("-m", "unittest", "discover")
            if (folder == "tests" || folder == "test") return RunCommand("python3", discover + listOf("-s", folder))
            if (folder == null || folder.split('/').any { it != "." && !it.matches(Regex("""[\p{L}\d_][\p{L}\d_.-]*""")) })
                return null
            return RunCommand("python3", discover, folder)
        }
    }
    if (python) return null
    if (paths.any { it in setOf("gradlew", "settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts") }) {
        val module = changed.filter { "/src/" in it }.map { it.substringBefore("/src/") }.distinct().singleOrNull()
            ?.takeIf { name -> name.matches(Regex("""[\w./-]+""")) && changed.all { it.startsWith("$name/") } &&
                ("$name/build.gradle" in paths || "$name/build.gradle.kts" in paths) }
        val task = if (module == null) "test" else moduleTask(module, paths)
        return gradleTest("gradlew" in paths, task)
    }
    if ("pom.xml" in paths) return RunCommand(if ("mvnw" in paths) "./mvnw" else "mvn", listOf("-o", "test"))
    return null
}
