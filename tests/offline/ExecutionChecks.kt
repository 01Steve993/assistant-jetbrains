package dev.luke.assistant

import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

internal suspend fun executionChecks(verify: (Boolean) -> Unit) {
    val base = Files.createTempDirectory("codetwill-execution").toRealPath()
    val root = base.resolve("registration").createDirectory()
    val cache = base.resolve("scratch")
    val runner = VerificationRunner(cache)
    val test = RunCommand("python3", listOf("-m", "unittest", "discover"))
    val broken = "def validate(email):\n    return True\n"
    val fixed = "def validate(email):\n    return '@' in email\n"
    val body = """
        import os, unittest
        from register import register

        class Registration(unittest.TestCase):
            def test_invalid(self):
                self.assertFalse(register('invalid'))
            def test_valid(self):
                self.assertTrue(register('a@example.org'))
                self.assertNotIn('CODETWILL_EVAL_KEY', os.environ)
                self.assertFalse(os.path.exists('.env'))
                self.assertFalse(os.path.exists('excluded.py'))
                self.assertFalse(os.path.exists('linked.py'))
                self.assertFalse(os.path.exists('linked-twice.py'))
    """.trimIndent()
    val disk = "def register(email):\n    return False\n"
    val buffer = "from validate import validate\ndef register(email):\n    return validate(email)\n"
    val buffers = mapOf("register.py" to buffer.toByteArray())
    fun image(code: String) = ProjectImage.capture(root, "excluded.py", buffers,
        mapOf("validate.py" to code.toByteArray(), "test_register.py" to body.toByteArray()))
    try {
        root.resolve("register.py").writeText(disk)
        root.resolve(".env").writeText("private")
        root.resolve("excluded.py").writeText("private")
        fun illegal(block: () -> Any) = verify(runCatching { block() }.isFailure)
        illegal { RunCommand("python3", listOf("a;rm")) }
        illegal { RunCommand("python3", listOf("../test.py")) }
        illegal { RunCommand("python3", listOf("-m", "unittest"), "../") }
        illegal { RunCommand("/bin/bash", listOf("-c", "echo")) }
        illegal { ProjectImage.capture(root, changes = mapOf("../outside.py" to byteArrayOf())) }
        illegal { ProjectImage.capture(root, changes = mapOf(".env" to byteArrayOf())) }
        illegal { ProjectImage.capture(root, changes = mapOf("file" to byteArrayOf(), "file/x" to byteArrayOf())) }
        val privateFile = base.resolve("outside.py").also { it.writeText("outside") }
        Files.createSymbolicLink(root.resolve("linked.py"), privateFile)
        Files.createLink(root.resolve("linked-twice.py"), privateFile)
        verify(!Privacy(root).allows(root.resolve("linked-twice.py")))
        illegal { ProjectImage.capture(root, changes = mapOf("linked.py" to byteArrayOf())) }
        illegal { ProjectImage.capture(root, changes = mapOf("linked-twice.py" to byteArrayOf())) }
        val simple = selectChecks(setOf("app/test_user.py", "app/signup.py", "app/generated/new_test.py"), listOf("app/signup.py"))
        verify(simple?.cwd == "app" && simple.kind == CheckKind.UNITTEST)
        val pytest = selectChecks(setOf("pytest.ini", "tests/test_a.py", "app/a.py"), listOf("app/a.py"))
        verify(pytest?.kind == CheckKind.PYTEST && pytest.cwd == ".")
        val android = selectChecks(setOf("gradlew", "settings.gradle.kts", "app/src/test/java/a/A.kt",
            "app/src/main/AndroidManifest.xml", "app/build.gradle.kts"), listOf("app/src/main/java/a/Service.kt"))
        verify(android?.program == "./gradlew" && ":app:testDebugUnitTest" in android.args && "--offline" in android.args)
        verify(selectChecks(setOf("pom.xml"), listOf("src/main/User.java"))?.kind == CheckKind.MAVEN)
        verify(selectChecks(setOf("readme.txt"), emptyList()) == null)
        val distRoot = base.resolve("dists")
        val launcher = distRoot.resolve("gradle-9.3.1-bin/hash/gradle-9.3.1/bin/gradle")
        launcher.parent.createDirectories()
        launcher.writeText("fixture")
        launcher.toFile().setExecutable(true)
        val gradleUrl = "https://services.gradle.org/distributions/gradle-9.3.1-bin.zip"
        verify(cachedGradle(gradleUrl, distRoot) == null)
        launcher.parent.parent.parent.resolve("gradle-9.3.1-bin.zip.ok").createFile()
        verify(cachedGradle(gradleUrl, distRoot) == launcher)
        verify(cachedGradle(gradleUrl.replace("9.3.1", "9.2.1"), distRoot) == null)
        verify(cachedGradle("file:///tmp/gradle-9.3.1-bin.zip", distRoot) == null)
        var prompts = 0
        var trusted = true
        suspend fun run(source: String, decision: RunApproval) = runner.run(test, RunSite.COPY,
            capture = { image(source) }, trusted = { trusted }) { preview ->
            prompts++
            verify(preview.command == test && preview.directory.startsWith(cache))
            verify(preview.executable.isAbsolute && preview.command.args == test.args)
            verify(preview.directory.resolve("register.py").readText() == buffer)
            decision
        }
        verify(run(broken, RunApproval.DENY).state == CheckState.DENIED)
        trusted = false
        verify(run(broken, RunApproval.ONCE).state == CheckState.UNTRUSTED && prompts == 1)
        trusted = true
        val failure = run(broken, RunApproval.ONCE)
        verify(failure.state == CheckState.FAILED && failure.exitCode == 1 && failure.tests == 2)
        verify("AssertionError" in failure.diagnostic && "a@example.org" !in failure.diagnostic)
        verify("test_register.py:6" in failure.diagnostic && base.toString() !in failure.diagnostic)
        val captured = image(fixed)
        val lines = captured.locations(root, root, "src/unknown.kt:2:2: error\nregister.py:999:1: error\n" +
            "register.py:1:1: error\ne: file://$root/register.py:3:7: error\nFile \"../outside.py\", line 1\n")
        verify(lines == listOf("register.py:1", "register.py:3"))
        val ok = run(fixed, RunApproval.SESSION)
        verify(ok.state == CheckState.PASSED && ok.tests == 2 && ok.version != failure.version)
        verify(run(fixed, RunApproval.DENY).state == CheckState.PASSED && prompts == 3)
        root.resolve("pyproject.toml").writeText("[tool.pytest.ini_options]\n")
        verify(run(fixed, RunApproval.DENY).state == CheckState.DENIED && prompts == 4)
        verify(root.resolve("register.py").readText() == disk && buffers.getValue("register.py").decodeToString() == buffer)
        verify(root.resolve("validate.py").notExists() && root.resolve("test_register.py").notExists())
        verify(cache.listDirectoryEntries().isEmpty())
        val changed = runner.run(test, RunSite.COPY, { image(fixed) }, { true }) {
            root.resolve("register.py").writeText("# concurrent edit")
            RunApproval.ONCE
        }
        verify(changed.state == CheckState.STALE && changed.exitCode == null)
        val noTests = runner.run(test, RunSite.COPY, { ProjectImage.capture(root) }, { true }) { RunApproval.ONCE }
        verify(noTests.state == CheckState.NO_TESTS && noTests.tests == 0)
        val pyCommand = RunCommand("python3", listOf("-m", "pytest", "-q"))
        verify(verificationEvidence(pyCommand, 0, "2 passed, 1 skipped in 0.02s", "").tests == 2)
        verify(verificationEvidence(pyCommand, 5, "no tests ran in 0.02s", "").state == CheckState.NO_TESTS)
        verify(verificationEvidence(test, 0, "Ran 99 tests in 0.1s\n\nOK", "").state == CheckState.NO_TESTS)
        verify(verificationEvidence(test, 0, "", "Ran 1 test in 0.1s\n\nOK (skipped=1)").state == CheckState.NO_TESTS)
        verify(verificationEvidence(RunCommand("gradle", listOf("compileKotlin")), 0, "", "").state == CheckState.COMPILED)
        val xml = root.resolve("app/build/test-results/test/TEST-Register.xml")
        xml.parent.createDirectories()
        xml.writeText("""<testsuite tests="2"><testcase/><testcase><skipped/></testcase></testsuite>""")
        val gradle = RunCommand("./gradlew", listOf(":app:test"))
        val reports = TestReports.before(root, gradle)
        verify(reports.changed() == null)
        xml.writeText("""<testsuite tests="2"><testcase/><testcase/></testsuite>""")
        verify(reports.changed()?.passed == 2)
        xml.writeText("""<testsuite tests="2"><testcase><failure/></testcase><testcase/></testsuite>""")
        verify(reports.changed()?.failed == 1)
        val cmd = RunCommand("python3", listOf("check.py"))
        root.resolve("check.py").writeText("print('Ran 9 tests in 0.1s\\n\\nOK')\n")
        val terminal = runner.run(cmd, RunSite.COPY, { ProjectImage.capture(root) }, { true }) {
            verify(!it.reusable)
            RunApproval.ONCE
        }
        verify(terminal.state == CheckState.COMPLETED && terminal.tests == null)
        verify(terminalText("ok\nAuthorization: Bearer fake\nnext") == "ok\n[已隐藏敏感行]\nnext")
        val mismatch = runner.run(cmd, RunSite.COPY, { ProjectImage.capture(root) }, { true }) {
            it.directory.resolve("extra.py").writeText("# late addition")
            RunApproval.ONCE
        }
        verify(mismatch.state == CheckState.STALE && mismatch.exitCode == null)
        val expired = runner.run(cmd, RunSite.COPY, { ProjectImage.capture(root) }, { true }) {
            runner.revoke()
            RunApproval.ONCE
        }
        verify(expired.state == CheckState.UNTRUSTED && expired.exitCode == null)
        val excluded = runner.run(cmd, RunSite.CURRENT, { image(fixed) }, { true }) { error("Unsaved proposal") }
        verify(excluded.state == CheckState.UNAVAILABLE)
        val runCurrent = runner.run(cmd, RunSite.CURRENT, { ProjectImage.capture(root) }, { true }) {
            verify(it.directory == root && !it.reusable)
            RunApproval.ONCE
        }
        verify(runCurrent.state == CheckState.COMPLETED)
        val unknown = runner.run(RunCommand("not_available_cdt", emptyList()), RunSite.COPY,
            { ProjectImage.capture(root) }, { true }) { error("Unavailable program") }
        verify(unknown.state == CheckState.UNAVAILABLE)
        val unchanged = image(fixed).version
        verify(unchanged != ProjectImage.capture(root, "excluded.py", mapOf("register.py" to byteArrayOf()),
            mapOf("validate.py" to fixed.toByteArray(), "test_register.py" to body.toByteArray())).version)
        val preview = ProjectImage.capture(root, changes = mapOf("register.py" to null,
            "src/signup.py" to buffer.toByteArray(), "src/validate.py" to fixed.toByteArray()))
        verify(!preview.contains("register.py") && preview.contains("src/signup.py") && preview.contains("src/validate.py"))
        val staleLease = RunDirectory(cache)
        staleLease.dir.resolve(".codetwill-run").writeText("foreign")
        verify(staleLease.dir in RunDirectory.leftovers(cache))
        illegal { staleLease.close() }
        verify(staleLease.dir.isDirectory())
        val external = base.resolve("outside")
        external.createDirectory().resolve("keep.txt").writeText("keep")
        RunDirectory(cache).use { lease -> Files.createSymbolicLink(lease.dir.resolve("link"), external) }
        verify(external.resolve("keep.txt").readText() == "keep")
        processChecks(root, cache, runner, cmd, verify)
    } finally {
        base.toFile().deleteRecursively()
    }
}

private suspend fun processChecks(
    root: Path, cache: Path, runner: VerificationRunner, cmd: RunCommand, verify: (Boolean) -> Unit
) = coroutineScope {
    val script = root.resolve("check.py")
    script.writeText("print('x' * 1000000)\nprint('API_KEY=hidden')\n")
    val verbose = runner.run(cmd, RunSite.COPY, { ProjectImage.capture(root) }, { true }) { RunApproval.ONCE }
    verify(verbose.state == CheckState.COMPLETED && verbose.output.length <= 8000 && "hidden" !in verbose.output)

    script.writeText("""
        import time, subprocess, sys, os
        child = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(8)'])
        with open("process.txt", "w") as f:
            f.write("%d %d" % (os.getpid(), child.pid))
        time.sleep(8)
    """.trimIndent())
    val deadline = VerificationRunner(cache, timeoutMs = 300)
    val timeout = deadline.run(cmd, RunSite.COPY, { ProjectImage.capture(root) }, { true }) { RunApproval.ONCE }
    verify(timeout.state == CheckState.TIMEOUT && timeout.elapsedMs in 200..5000)
    for (cancel in listOf(true, false)) {
        val ready = CompletableDeferred<Path>()
        val job = async {
            runner.run(cmd, RunSite.COPY, { ProjectImage.capture(root) }, { true }) {
                ready.complete(it.directory)
                RunApproval.ONCE
            }
        }
        val project = ready.await()
        val file = project.resolve("process.txt")
        val pids = withTimeout(5000) {
            while (!file.exists() || file.fileSize() == 0L) delay(20)
            delay(80)
            file.readText().split(' ').map { ProcessHandle.of(it.toLong()).get() }
        }
        if (cancel) job.cancelAndJoin() else {
            runner.revoke()
            verify(job.await().state == CheckState.CANCELLED)
        }
        withTimeout(3000) { while (pids.any { it.isAlive }) delay(20) }
        verify(!project.exists() && pids.none { it.isAlive })
    }
}
