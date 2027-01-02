package sandbox

import dev.luke.assistant.*
import java.io.File
import java.nio.file.Path
import kotlin.io.path.*

/** A real offline two-module JVM build using only the installed Android Studio toolchain. */
suspend fun gradleVerificationTest(report: File) {
    val url = System.getProperty("sandbox.gradle.url") ?: return
    val installed = cachedGradle(url, Path.of(System.getProperty("user.home"), ".gradle/wrapper/dists"))
        ?: error("No matching installed distribution")
    val sdk = Path.of(System.getProperty("idea.home.path"))
    val compiler = sdk.resolve("plugins/Kotlin/kotlinc")
    val fixture = report.toPath().parent.resolve("jvm").createDirectory()
    fun put(path: String, text: String) {
        val target = fixture.resolve(path)
        target.parent.createDirectories()
        target.writeText(text)
    }
    put("settings.gradle", "rootProject.name='registration'\ninclude 'logic', 'app'\n")
    put("logic/build.gradle", """
        tasks.register('compileKotlin', Exec) {
            commandLine '$compiler/bin/kotlinc', 'src/Mail.kt', '-jvm-target', '25', '-d', 'build/classes'
        }
    """.trimIndent())
    put("app/build.gradle", """
        plugins { id 'java' }
        dependencies {
            testImplementation files('../logic/build/classes', '$compiler/lib/kotlin-stdlib.jar',
                '$sdk/lib/junit4.jar', '$sdk/lib/testFramework.jar')
        }
        tasks.named('compileTestJava') { dependsOn ':logic:compileKotlin' }
        test { useJUnit() }
    """.trimIndent())
    put("app/src/test/java/RegistrationTest.java", """
        import org.junit.Test;
        import static org.junit.Assert.*;
        public class RegistrationTest {
            @Test public void valid() { assertTrue(MailKt.valid("a@b.com")); }
            @Test public void invalid() { assertFalse(MailKt.valid("b")); }
        }
    """.trimIndent())
    val path = "logic/src/Mail.kt"
    put(path, "fun valid(value: String) = true\n")
    val runner = VerificationRunner(fixture.parent.resolve("leases"))
    suspend fun run(body: String) = runner.run(gradleTest(false, ":app:test"), RunSite.COPY,
        { ProjectImage.capture(fixture, changes = mapOf(path to body.toByteArray())) },
        { true }, RunTools(gradle = installed)) { request ->
        check(request.executable == installed && "--offline" in request.command.args)
        RunApproval.ONCE
    }
    val wrong = run("fun valid(value: String) = missing(value)\n")
    check(wrong.state == CheckState.FAILED && "unresolved reference" in wrong.output.lowercase()) { wrong }
    check("logic/src/Mail.kt:1" in wrong.diagnostic) { wrong.diagnostic }
    val success = run("fun valid(value: String) = '@' in value\n")
    check(success.state == CheckState.PASSED && success.tests == 2) { success }
    check(fixture.resolve("app/build").notExists() && fixture.resolve(path).readText().endsWith("true\n"))
    report.appendText("PASS offline Gradle multi-module Kotlin failure then two Java JUnit tests without writing to source\n")
    moduleGradleTest(report, sdk, installed)
}
