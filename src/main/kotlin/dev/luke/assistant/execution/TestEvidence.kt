package dev.luke.assistant

import java.nio.file.*
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException

internal data class TestCount(val passed: Int, val failed: Int)

/** Ignore old reports and skipped tests. Never resolve external XML content supplied by a build. */
internal class TestReports private constructor(private val root: Path, private val directory: String) {
    private fun reports(): Map<Path, String> {
        val results = mutableMapOf<Path, String>()
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                if (dir != root && (dir.fileName.toString().startsWith('.') ||
                        dir.fileName.toString() in listOf("node_modules", "venv", "out")))
                    FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile && file.fileName.toString().let { it.startsWith("TEST-") && it.endsWith(".xml") } &&
                    "/$directory/" in ("/" + root.relativize(file).toString().replace('\\', '/')) && file.toRealPath() == file) {
                    if (results.size >= 2000) throw ServiceProblem("测试报告过多，请缩小验证范围。")
                    results[file] = "${attrs.fileKey()}:${attrs.size()}:${attrs.lastModifiedTime()}"
                }
                return FileVisitResult.CONTINUE
            }
        })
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
        for (file in changed) {
            remaining -= Files.size(file)
            if (remaining < 0) return null
            try {
                Files.newInputStream(file, NOFOLLOW_LINKS).use {
                    val reader = xml.createXMLStreamReader(it)
                    try {
                        var open = false
                        var skipped = false
                        var failure = false
                        while (reader.hasNext()) {
                            when (reader.next()) {
                                XMLStreamConstants.DTD -> return null
                                XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                                    "testcase" -> {
                                        if (open) return null
                                        open = true
                                        skipped = false
                                        failure = false
                                    }
                                    "skipped" -> skipped = true
                                    "failure", "error" -> failure = true
                                }
                                XMLStreamConstants.END_ELEMENT -> if (reader.localName == "testcase" && open) {
                                    if (failure) failed++ else if (!skipped) passed++
                                    open = false
                                }
                            }
                        }
                    } finally { reader.close() }
                }
            } catch (_: XMLStreamException) {
                return null
            }
        }
        return TestCount(passed, failed)
    }

    companion object {
        fun before(directory: Path, command: RunCommand) = TestReports(directory, when (command.kind) {
            CheckKind.GRADLE -> "build/test-results"
            CheckKind.MAVEN -> "target/surefire-reports"
            else -> error("This test runner does not use JUnit XML")
        })
    }
}

private val unittest = Regex("""(?m)^Ran (\d{1,8}) tests? in [\d.]+s\s+(OK|FAILED)(?: \(([^)\n]*)\))?$""")
private val testProblem = Regex("""\b(AssertionError|ImportError|ModuleNotFoundError|NameError|TypeError|ValueError|RuntimeError|AttributeError|IndexError|SyntaxError|KeyError|NullPointerException|IllegalArgumentException|Unresolved reference|cannot find symbol|Compilation error)\b""")
private val sensitive = Regex("""(?i)authorization|password|credential|token|cookie|secret|api.?key|bearer |sk-[a-z0-9]+|private key""")
private val ansi = Regex("""\x1b\[[0-?]*[ -/]*[@-~]""")

internal fun terminalText(text: String) = ansi.replace(text, "").takeLast(16384).lineSequence()
    .map { line -> if (sensitive.containsMatchIn(line)) "[已隐藏敏感行]" else line.filterNot(Char::isISOControl).take(512) }
    .joinToString("\n").takeLast(8000)

internal fun verificationEvidence(
    command: RunCommand, exit: Int, stdout: String, stderr: String, xml: TestCount? = null
): CheckResult {
    val out = ansi.replace(stdout, "").trimEnd()
    val err = ansi.replace(stderr, "").trimEnd()
    var failed = exit != 0
    val count = when (command.kind) {
        CheckKind.UNITTEST -> {
            val result = unittest.findAll(err).lastOrNull()?.takeIf { it.range.last == err.lastIndex }
            if (result?.groupValues?.get(2) == "FAILED") failed = true
            result?.let {
                val skips = Regex("""skipped=(\d{1,8})""").find(it.groupValues[3])?.groupValues?.get(1)?.toInt() ?: 0
                (it.groupValues[1].toInt() - skips).coerceAtLeast(0)
            } ?: 0
        }
        CheckKind.PYTEST -> {
            val summary = out.substringAfterLast('\n').trim('=', ' ')
            if (exit == 5 && "no tests ran" in summary) failed = false
            if (Regex("""\b[1-9]\d* (?:failed|errors?)\b""").containsMatchIn(summary)) failed = true
            if (Regex(""" in [\d.]+s(?: \([\d:]+\))?$""").containsMatchIn(summary))
                Regex("""(?:^|, )(\d{1,8}) passed\b""").find(summary)?.groupValues?.get(1)?.toInt() ?: 0 else 0
        }
        CheckKind.GRADLE, CheckKind.MAVEN -> {
            if (xml != null && xml.failed > 0) failed = true
            if (xml == null) 0 else xml.passed + xml.failed
        }
        else -> null
    }
    val state = when {
        failed -> CheckState.FAILED
        count == 0 -> CheckState.NO_TESTS
        count != null -> CheckState.PASSED
        command.kind == CheckKind.COMPILE -> CheckState.COMPILED
        else -> CheckState.COMPLETED
    }
    // Only known labels cross the model boundary. Raw terminal content stays in the active local view.
    val diagnostic = if (failed) testProblem.findAll("$err\n$out").map { it.value }.distinct().take(4).joinToString(", ") else ""
    return CheckResult(state, count, exit, diagnostic = diagnostic, output = terminalText("$out\n$err").trim())
}
