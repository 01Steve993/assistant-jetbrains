package sandbox

import dev.luke.assistant.*
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Path
import kotlin.io.path.*

/** Real Gradle task in a project beyond the byte limit. No artifact repositories or downloads. */
internal suspend fun moduleGradleTest(report: File, sdk: Path, installed: Path) {
    val root = report.toPath().parent.resolve("large-gradle").createDirectory()
    fun put(path: String, text: String) = root.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(text)
    }
    put("settings.gradle", "rootProject.name = 'scoped'\ninclude ':app', ':logic', ':bulk'\n")
    put("build.gradle", "// keep the original build and settings")
    put("gradle/libs.versions.toml", "[versions]\nexample = '1.0'\n")
    put("bulk/build.gradle", "plugins { id 'java' }")
    val large = put("bulk/src/main/resources/asset.bin", "")
    RandomAccessFile(large.toFile(), "rw").use { it.setLength(65L * 1024 * 1024) }
    put("logic/build.gradle", "plugins { id 'java-library' }")
    put("app/build.gradle", """
        plugins { id 'java' }
        dependencies {
            implementation project(':logic')
            testImplementation files('libs/junit4.jar', 'libs/testFramework.jar')
        }
        test { useJUnit() }
    """.trimIndent())
    val libs = root.resolve("app/libs").createDirectory()
    for (jar in listOf("junit4.jar", "testFramework.jar")) sdk.resolve("lib/$jar").copyTo(libs.resolve(jar))
    val method = "logic/src/main/java/Logic.java"
    val caller = "app/src/main/java/Register.java"
    val test = "app/src/test/java/RegisterTest.java"
    put(method, "public class Logic { public static boolean valid(String s) { return false; } }")
    put(caller, "public class Register {}")
    put(test, """
        import org.junit.Test;
        import static org.junit.Assert.*;
        public class RegisterTest {
            @Test public void valid() { assertTrue(Register.register("a@b.com")); }
            @Test public void invalid() { assertFalse(Register.register("invalid")); }
        }
    """.trimIndent())
    val command = gradleTest(false, ":app:test")
    val runner = VerificationRunner(root.parent.resolve("leases"))
    val draft = "public class Register { static boolean register(String s) { return Logic.valid(s); } }"
    suspend fun run(value: String): CheckResult {
        val logic = "public class Logic { public static boolean valid(String s) { return $value; } }"
        return runner.run(command, RunSite.COPY, {
            verificationImage(root, command, RunSite.COPY, buffers = mapOf(caller to draft.toByteArray()),
                changes = mapOf(method to logic.toByteArray()))
        }, { true }, RunTools(gradle = installed)) { preview ->
            check(preview.scope.modules == listOf(":app", ":logic") && preview.scope.omitted == listOf(":bulk"))
            check(preview.scope.tasks == listOf(":app:test") && preview.scope.bytes < 64L * 1024 * 1024)
            check(preview.directory != root && preview.directory.resolve("bulk/build.gradle").isRegularFile() &&
                preview.directory.resolve("bulk/src").notExists())
            check(preview.directory.resolve("settings.gradle").readText() == root.resolve("settings.gradle").readText())
            RunApproval.ONCE
        }
    }
    val failed = run("true")
    check(failed.state == CheckState.FAILED && failed.tests == 2) { failed }
    val result = run("s.contains(\"@\")")
    check(result.state == CheckState.PASSED && result.tests == 2 && result.scope?.partial == true &&
        result.version != failed.version) { result }
    check(root.resolve(caller).readText() == "public class Register {}" && root.resolve(method).readText().contains("return false"))
    check(root.resolve("app/build").notExists() && root.resolve("logic/build").notExists())
    report.appendText("PASS scoped offline Gradle failed then passed two JUnit tests. ${result.scope.details}\n")
}
