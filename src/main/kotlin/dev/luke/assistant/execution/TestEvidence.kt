package dev.luke.assistant

import java.nio.file.*
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

internal data class TestCount(val passed: Int, val failed: Int)

/** Ignore old reports and skipped tests. Never resolve external XML content supplied by a build. */
internal class TestReports private constructor(
    private val root: Path, private val directories: Set<Path>, private val exact: Boolean,
    private val checkActive: () -> Unit
) {
    private fun reports(): Map<Path, String> {
        val results = mutableMapOf<Path, String>()
        val visitor = object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkActive()
                if (exact && dir !in directories) return FileVisitResult.SKIP_SUBTREE
                return if (dir != root && (dir.fileName.toString().startsWith('.') ||
                        dir.fileName.toString() in listOf("node_modules", "venv", "out")))
                    FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkActive()
                if (attrs.isRegularFile && file.fileName.toString().let { it.startsWith("TEST-") && it.endsWith(".xml") } &&
                    (if (exact) file.parent in directories else file.parent.endsWith(directories.single())) &&
                    file.toRealPath() == file) {
                    if ("unix" in file.fileSystem.supportedFileAttributeViews() &&
                        Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS) != 1)
                        throw ServiceProblem("测试报告包含共享链接，无法确认结果。")
                    if (results.size >= 2000) throw ServiceProblem("测试报告过多，请缩小验证范围。")
                    results[file] = "${attrs.fileKey()}:${attrs.size()}:${attrs.lastModifiedTime()}"
                }
                return FileVisitResult.CONTINUE
            }
        }
        if (exact) {
            for (directory in directories) {
                if (Files.isDirectory(directory, NOFOLLOW_LINKS) && directory.toRealPath() == directory)
                    Files.walkFileTree(directory, visitor)
            }
        } else Files.walkFileTree(root, visitor)
        return results
    }
    private val previous = reports()

    fun changed(): TestCount? {
        val changed = reports().filter { (file, stamp) -> previous[file] != stamp }.keys
        if (changed.isEmpty()) return null
        val xml = XMLInputFactory.newFactory().apply {
            setProperty(XMLInputFactory.SUPPORT_DTD, false)
            setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        }
        var passed = 0
        var failed = 0
        var remaining = 32L * 1024 * 1024
        val exercised = mutableSetOf<Path>()
        for (file in changed) {
            checkActive()
            remaining -= Files.size(file)
            if (remaining < 0) return null
            try {
                Files.newInputStream(file, NOFOLLOW_LINKS).use {
                    val reader = xml.createXMLStreamReader(it)
                    try {
                        val count = reader.readReport() ?: return null
                        if (count.passed + count.failed > 0) exercised.add(file.parent)
                        passed += count.passed
                        failed += count.failed
                    } finally { reader.close() }
                }
            } catch (_: XMLStreamException) {
                return null
            }
        }
        if (exact && failed == 0 && passed > 0 && !exercised.containsAll(directories)) return null
        return TestCount(passed, failed)
    }

    companion object {
        fun before(directory: Path, command: RunCommand, checkActive: () -> Unit = {}): TestReports {
            if (command.kind == CheckKind.MAVEN)
                return TestReports(directory, setOf(Path.of("target/surefire-reports")), false, checkActive)
            check(command.kind == CheckKind.GRADLE)
            val paths = command.gradleTasks.mapTo(mutableSetOf()) { task ->
                val suffix = Path.of("build/test-results", task.substringAfterLast(':'))
                if (':' !in task) return TestReports(directory, setOf(suffix), false, checkActive)
                val module = task.substringBeforeLast(':').removePrefix(":").replace(':', '/')
                directory.resolve(module).resolve(suffix)
            }
            return TestReports(directory, paths, true, checkActive)
        }
    }
}

/** Gradle and Surefire produce one suite per TEST-*.xml. A partial report is not proof of success. */
private fun XMLStreamReader.readReport(): TestCount? {
    val counts = mutableMapOf("tests" to 0, "failures" to 0, "errors" to 0, "skipped" to 0)
    val declared = mutableMapOf<String, Int>()
    var depth = 0
    var inCase = false
    var result: String? = null
    while (hasNext()) {
        when (next()) {
            XMLStreamConstants.DTD -> return null
            XMLStreamConstants.START_ELEMENT -> {
                depth++
                if (depth == 1 && localName != "testsuite") return null
                when (localName) {
                    "testsuite" -> {
                        if (depth != 1) return null
                        for (key in counts.keys) {
                            val value = getAttributeValue(null, key) ?: continue
                            declared[key] = value.toIntOrNull() ?: return null
                        }
                    }
                    "testcase" -> {
                        if (depth != 2) return null
                        inCase = true
                        result = null
                    }
                    "skipped", "failure", "error" -> {
                        if (!inCase || depth != 3) return null
                        val status = if (localName == "skipped") localName else localName + "s"
                        if (result != null && status != result) return null
                        result = status
                    }
                }
            }
            XMLStreamConstants.END_ELEMENT -> {
                if (localName == "testcase") {
                    counts["tests"] = counts.getValue("tests") + 1
                    result?.let { counts[it] = counts.getValue(it) + 1 }
                    inCase = false
                }
                depth--
            }
        }
    }
    if (declared.any { (name, n) -> n != counts[name] }) return null
    val failed = counts.getValue("failures") + counts.getValue("errors")
    return TestCount(counts.getValue("tests") - failed - counts.getValue("skipped"), failed)
}

private val unittest = Regex("""(?m)^Ran (\d{1,8}) tests? in [\d.]+s\s+(OK|FAILED)(?: \(([^)\n]*)\))?$""")
private val emptyUnittest = Regex("""(?m)^Ran 0 tests in \d+\.\d+s\s+NO TESTS RAN\z""")
private val testProblem = Regex("""\b(AssertionError|ImportError|ModuleNotFoundError|NameError|TypeError|ValueError|RuntimeError|AttributeError|IndexError|SyntaxError|KeyError|NullPointerException|IllegalArgumentException|Unresolved reference|cannot find symbol|Compilation error)\b""")
private val sensitive = Regex("""(?i)authorization|password|credential|token|cookie|secret|api.?key|bearer |sk-[a-z0-9]+|private key""")
private val ansi = Regex("""\x1b\[[0-?]*[ -/]*[@-~]""")

internal fun terminalText(text: String) = ansi.replace(text, "").takeLast(16384).lineSequence()
    .map { line -> if (sensitive.containsMatchIn(line)) "[已隐藏敏感行]" else line.filterNot(Char::isISOControl).take(512) }
    .joinToString("\n").takeLast(8000)

private fun compiled(command: RunCommand, out: String): Boolean {
    val task = command.gradleTask
        ?: return "BUILD SUCCESS" in out && Regex("""\bCompiling \d+ source files?\b""").containsMatchIn(out)
    val suffix = ":" + task.removePrefix(":")
    return out.lineSequence().any { line ->
        line.startsWith("> Task ") && line.removePrefix("> Task ").removeSuffix(" UP-TO-DATE").let {
            if (':' in task) it == suffix else it.endsWith(suffix)
        }
    }
}

internal fun verificationEvidence(
    command: RunCommand, exit: Int, stdout: String, stderr: String, xml: TestCount? = null,
    scoped: Boolean = false
): CheckResult {
    val out = ansi.replace(stdout, "").trimEnd()
    val err = ansi.replace(stderr, "").trimEnd()
    var failed = exit != 0
    val count = when (command.kind) {
        CheckKind.UNITTEST -> if (exit == 5 && emptyUnittest.containsMatchIn(err)) {
            failed = false
            0
        } else {
            val result = unittest.findAll(err).lastOrNull()?.takeIf { it.range.last == err.lastIndex }
            if (result?.groupValues?.get(2) == "FAILED") failed = true
            result?.let {
                val skips = Regex("""skipped=(\d{1,8})""").find(it.groupValues[3])?.groupValues?.get(1)?.toInt() ?: 0
                (it.groupValues[1].toInt() - skips).coerceAtLeast(0)
            }
        }
        CheckKind.PYTEST -> {
            val summary = out.substringAfterLast('\n').trim('=', ' ')
            val empty = summary.startsWith("no tests ran in ")
            if (exit == 5 && empty) failed = false
            if (Regex("""\b[1-9]\d* (?:failed|errors?)\b""").containsMatchIn(summary)) failed = true
            val timed = Regex(""" in [\d.]+s(?: \([\d:]+\))?$""").containsMatchIn(summary)
            when {
                !timed -> null
                empty -> 0
                else -> Regex("""(?:^|, )(\d{1,8}) (?:passed|failed|errors?|xfailed|xpassed|skipped)\b""")
                    .findAll(summary).toList().takeIf { it.isNotEmpty() }?.sumOf {
                        if (it.value.endsWith(" skipped")) 0 else it.groupValues[1].toInt()
                    }
            }
        }
        CheckKind.GRADLE, CheckKind.MAVEN -> xml?.let {
            if (it.failed > 0) failed = true
            if (!failed && it.passed > 0 && (scoped || command.gradleTasks.size > 1) &&
                command.gradleTasks.any { task -> out.lineSequence().none { line -> line.trimEnd() == "> Task $task" } })
                null else it.passed + it.failed
        }
        else -> null
    }
    val state = when {
        failed -> CheckState.FAILED
        count == 0 -> CheckState.NO_TESTS
        count != null -> CheckState.PASSED
        command.kind == CheckKind.COMPILE && compiled(command, out) -> CheckState.COMPILED
        else -> CheckState.COMPLETED
    }
    // Only known labels cross the model boundary. Raw terminal content stays in the active local view.
    val diagnostic = when {
        failed -> testProblem.findAll("$err\n$out").map { it.value }.distinct().take(4).joinToString(", ")
        state == CheckState.COMPLETED && command.kind == CheckKind.GRADLE && (scoped || command.gradleTasks.size > 1) ->
            "未取得每个模块任务的实际执行记录及本次有效测试报告，无法确认测试通过。"
        else -> ""
    }
    return CheckResult(state, count, exit, diagnostic = diagnostic, output = terminalText("$out\n$err").trim())
}
