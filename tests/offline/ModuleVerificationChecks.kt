package dev.luke.assistant

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.io.path.*

internal suspend fun moduleVerificationChecks(verify: (Boolean) -> Unit) {
    val base = Files.createTempDirectory("codetwill-modules").toRealPath()
    val root = base.resolve("project").createDirectory()
    val cache = base.resolve("runs")
    val runner = VerificationRunner(cache)
    fun put(name: String, text: String) = root.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(text)
    }
    fun large(name: String) = put(name, "").also {
        RandomAccessFile(it.toFile(), "rw").use { file -> file.setLength(64L * 1024 * 1024 + 1) }
    }
    val command = gradleTest(true, ":app:test")
    val source = "lib/src/main/java/Value.java"
    val update = mapOf(source to "new".toByteArray())
    suspend fun image(
        run: RunCommand = command, edits: Map<String, ByteArray?> = update,
        drafts: Map<String, ByteArray> = emptyMap(), moves: Map<String, String> = emptyMap(),
        exclusions: String = "", site: RunSite = RunSite.COPY,
        indexed: suspend ((String) -> Boolean) -> Set<String>? = { null }
    ) = verificationImage(root, run, site, exclusions, drafts, edits, moves, indexed = indexed)
    suspend fun refused(reason: String, capture: suspend () -> ProjectImage) {
        val result = runner.run(command, RunSite.COPY, capture, { true }) { error("Incomplete verification reached approval") }
        verify(result.state == CheckState.UNAVAILABLE && result.exitCode == null && reason in result.diagnostic)
    }
    try {
        val settings = put("settings.gradle.kts", """
            rootProject.name = "sample"
            include(":lib", ":app", ":data:base", ":bulk")
        """.trimIndent())
        put("build.gradle.kts", "// no root plugin")
        val build = put("app/build.gradle.kts", """
            plugins { java }
            dependencies { implementation(project(":lib")) }
        """.trimIndent())
        put("lib/build.gradle", "plugins { id 'java-library' }\ndependencies { api project(path: ':data:base') }")
        put("data/base/build.gradle", "plugins { id 'java' }")
        put("bulk/build.gradle", "plugins { id 'java' }")
        val catalog = put("gradle/libs.versions.toml", "[versions]\njava = \"25\"")
        put("gradle/wrapper/gradle-wrapper.properties", "# local")
        val original = put(source, "original")
        val transitive = put("data/base/src/main/java/Record.java", "record")
        val caller = "app/src/main/java/Client.java"
        val test = "app/src/test/java/ClientTest.java"
        put(caller, "client")
        put(test, "test")
        val wrapper = put("gradlew", "#!/bin/sh\nexit 12\n")
        check(wrapper.toFile().setExecutable(true))
        val huge = large("bulk/src/main/resources/data.bin")
        val projectPaths = setOf("gradlew", "settings.gradle.kts", "lib/build.gradle", "app/build.gradle.kts", test)
        val touched = listOf(caller, source, test)
        verify(gradleModuleTests(projectPaths, touched)?.gradleTasks == listOf(":app:test"))
        val moreTests = projectPaths + "lib/src/test/java/ValueTest.java"
        verify(gradleModuleTests(moreTests, touched)?.gradleTasks == listOf(":app:test", ":lib:test"))
        verify(gradleModuleTests(projectPaths - test, listOf(source, caller)) == null)
        verify(gradleModuleTests(projectPaths, touched + "shared.gradle") == null)
        verify(gradleModuleTests(projectPaths, touched + "unknown/src/main/K.kt") == null)
        val overIndex = image(indexed = { include ->
            if (include("bulk/src/main/resources/data.bin")) throw ImageLimit()
            Files.walk(root).use { paths -> paths.filter(Files::isRegularFile).map { root.relativize(it).toString() }
                .filter { include(it) }.toList().toSet() }
        })
        verify(overIndex.scope.omitted == listOf(":bulk"))
        val scoped = image(drafts = mapOf(caller to "draft".toByteArray()))
        verify(scoped.scope.modules == listOf(":app", ":data:base", ":lib") && scoped.scope.omitted == listOf(":bulk"))
        verify(scoped.scope.tasks == listOf(":app:test") && scoped.scope.files == scoped.size)
        verify(scoped.scope.bytes in 1..64L * 1024 * 1024 && "未覆盖" in scoped.scope.details)
        verify(scoped.contains("bulk/build.gradle") && !scoped.contains("bulk/src/main/resources/data.bin"))
        val copy = base.resolve("copy")
        scoped.writeTo(copy)
        verify(copy.resolve(source).readText() == "new" && copy.resolve(caller).readText() == "draft")
        verify(copy.resolve(test).readText() == "test" && copy.resolve("data/base/src/main/java/Record.java").readText() == "record")
        verify(copy.resolve("gradle/libs.versions.toml").readText() == catalog.readText() &&
            copy.resolve("gradle/wrapper/gradle-wrapper.properties").isRegularFile() && copy.resolve("gradlew").isExecutable())
        verify(Files.walk(copy).use { it.filter(Files::isRegularFile).mapToLong(Files::size).sum() } == scoped.scope.bytes)
        verify(original.readText() == "original" && root.resolve(caller).readText() == "client")
        verify(image().version != scoped.version)
        val renamed = "lib/src/main/java/Next.java"
        check(original.toFile().setExecutable(true))
        val moved = image(edits = mapOf(source to null, renamed to "updated".toByteArray()), moves = mapOf(source to renamed))
        val moveRoot = base.resolve("moved")
        moved.writeTo(moveRoot)
        verify(!moved.contains(source) && moveRoot.resolve(renamed).isExecutable() && moveRoot.resolve(renamed).readText() == "updated")
        refused("范围", { image(edits = mapOf("bulk/src/main/java/Other.java" to "new".toByteArray())) })
        refused("范围", { image(drafts = mapOf("bulk/src/main/resources/data.bin" to byteArrayOf())) })
        refused("范围", { image(edits = mapOf(source to null, "bulk/src/New.java" to byteArrayOf()),
            moves = mapOf(source to "bulk/src/New.java")) })
        refused("8,000", { image(site = RunSite.CURRENT) })
        refused("模块", { image(gradleTest(true, "test")) })
        refused("模块", { image(RunCommand("./gradlew", listOf(":app:test", "--dry-run"))) })
        refused("模块", { image(gradleTest(true, ":missing:test")) })
        refused("配置", { image(drafts = mapOf("settings.gradle.kts" to "include(findProperty(\"module\"))".toByteArray())) })
        refused("配置", { image(edits = mapOf("app/build.gradle.kts" to
            "dependencies { implementation(project(name)) }".toByteArray())) })
        refused("配置", { image(edits = mapOf("app/build.gradle.kts" to
            "sourceSets.main.java.srcDir(\"../bulk/src\")".toByteArray())) })
        refused("配置", { image(drafts = mapOf("settings.gradle.kts" to
            (settings.readText() + "\nproject(\":lib\").projectDir = file(\"other\")").toByteArray())) })
        refused("配置", { image(drafts = mapOf("lib/build.gradle" to
            "dependencies { implementation project(':unknown') }".toByteArray())) })
        val parent = put("data/build.gradle.kts", "subprojects { apply(from = provider.get()) }")
        refused("配置", { image() })
        parent.deleteExisting()
        refused("范围", { image(edits = mapOf("bulk/build.gradle" to "plugins { java }".toByteArray())) })
        refused("配置", { image(edits = mapOf("app/build.gradle.kts" to
            "dependencies { implementation(projects.lib) }".toByteArray())) })
        refused("配置", { image(edits = mapOf("app/build.gradle.kts" to
            "dependencies { implementation(files(\"../bulk/src/main/classes\")) }".toByteArray())) })
        val props = put("gradle.properties", "private=excluded")
        refused("排除", { image() })
        props.deleteExisting()
        val privateTest = put("app/src/test/.noai", "")
        refused("排除", { image() })
        privateTest.deleteExisting()
        val settingsWithCatalog = """
            pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories { mavenCentral() }
                versionCatalogs { create("versions") { from(files("gradle/versions.toml")) } }
            }
        """.trimIndent() + "\n" + settings.readText()
        val shared = put("gradle/versions.toml", "[versions]\nexample = '1'")
        val infra = put("buildSrc/src/main/java/Helper.java", "class Helper {}")
        val richer = image(drafts = mapOf("settings.gradle.kts" to settingsWithCatalog.toByteArray()))
        verify(richer.contains("gradle/versions.toml") && richer.contains("buildSrc/src/main/java/Helper.java"))
        shared.deleteExisting()
        infra.deleteExisting()
        refused("配置", { image(drafts = mapOf("settings.gradle.kts" to settingsWithCatalog.toByteArray())) })
        refused("配置", { image(edits = mapOf("app/build.gradle.kts" to
            "plugins { id(\"custom.source.layout\") }".toByteArray())) })
        refused("配置", { image(drafts = mapOf("settings.gradle.kts" to
            ("pluginManagement { includeBuild(\"build-logic\") }\n" + settings.readText()).toByteArray())) })
        refused("排除", { image(exclusions = test) })
        refused("排除", { image(exclusions = "gradle/libs.versions.toml") })
        refused("排除", { image(exclusions = "lib/build.gradle") })
        refused("排除", { image(indexed = { include ->
            Files.walk(root).use { paths -> paths.filter(Files::isRegularFile).map { root.relativize(it).toString() }
                .filter { it != test && include(it) }.toList().toSet() }
        }) })
        val symlink = Files.createSymbolicLink(root.resolve("app/src/test/java/Alias.java"), original)
        refused("排除", { image() })
        symlink.deleteExisting()
        val hardlink = Files.createLink(root.resolve("data/base/src/main/java/Hard.java"), base.resolve("outside").also { it.writeText("outside") })
        refused("排除", { image() })
        hardlink.deleteExisting()
        val dependency = large("data/base/src/main/resources/too-big.bin")
        refused("依赖", { image() })
        dependency.deleteExisting()
        val denied = runner.run(command, RunSite.COPY, { image() }, { true }) {
            verify(!it.reusable && it.scope.tasks == listOf(":app:test") && it.directory.startsWith(cache))
            RunApproval.DENY
        }
        verify(denied.state == CheckState.DENIED && denied.exitCode == null && denied.scope?.partial == true)
        val timed = VerificationRunner(cache, timeoutMs = 60).run(command, RunSite.COPY, {
            delay(500)
            image()
        }, { true }) { error("Snapshot timeout reached approval") }
        verify(timed.state == CheckState.TIMEOUT && timed.exitCode == null)
        val revoked = runner.run(command, RunSite.COPY, { image() }, { true }) {
            runner.revoke()
            RunApproval.ONCE
        }
        verify(revoked.state == CheckState.UNTRUSTED && revoked.exitCode == null && revoked.scope?.partial == true)
        for (changed in listOf(transitive, catalog, build, settings)) {
            val stale = runner.run(command, RunSite.COPY, { image() }, { true }) {
                changed.appendText("\n")
                RunApproval.ONCE
            }
            verify(stale.state == CheckState.STALE && stale.exitCode == null && stale.scope?.partial == true)
        }
        val protected = runner.run(command, RunSite.CURRENT, { image(edits = emptyMap()) }, { true }) {
            error("Module snapshot reached the working tree")
        }
        verify(protected.state == CheckState.UNAVAILABLE && protected.exitCode == null)
        val other = runner.run(gradleTest(true, ":lib:test"), RunSite.COPY, { image() }, { true }) {
            error("Scope authorized for a different command")
        }
        verify(other.state == CheckState.UNAVAILABLE && other.exitCode == null)
        val cancelled = runCatching {
            var calls = 0
            verificationImage(root, command, RunSite.COPY, checkActive = {
                if (++calls == 8) throw CancellationException("stop")
            })
        }.exceptionOrNull()
        verify(cancelled is CancellationException)
        val both = RunCommand("./gradlew", command.args + ":lib:test")
        verify(both.kind == CheckKind.GRADLE && both.gradleTask == null)
        verify(RunCommand("gradle", listOf(":app:test", "test")).kind == CheckKind.TERMINAL)
        verify(RunCommand("gradle", listOf(":app:test", ":app:classes")).kind == CheckKind.TERMINAL)
        val fresh = "<testsuite tests=\"1\"><testcase/></testsuite>"
        val empty = "<testsuite tests=\"0\"/>"
        val skipped = "<testsuite tests=\"1\"><testcase><skipped/></testcase></testsuite>"
        fun report(module: String, xml: String) =
            "mkdir -p $module/build/test-results/test\n" +
                "echo '$xml' > $module/build/test-results/test/TEST-One.xml\n"
        suspend fun launch(run: RunCommand, script: String): CheckResult {
            wrapper.writeText("#!/bin/sh\nset -e\n$script\n")
            return runner.run(run, RunSite.COPY, { image(run) }, { true }) { request ->
                verify(request.scope.tasks == run.gradleTasks && request.scope.omitted == listOf(":bulk"))
                RunApproval.ONCE
            }
        }
        val appTask = "echo '> Task :app:test'\n"
        val tasks = appTask + "echo '> Task :lib:test'\n"
        val appXml = report("app", fresh)
        verify(launch(both, tasks + appXml).state == CheckState.COMPLETED)
        verify(launch(both, tasks + appXml + report("lib", skipped)).state != CheckState.PASSED)
        verify(launch(both, appTask + appXml + report("lib", fresh)).state != CheckState.PASSED)
        val passed = launch(both, tasks + appXml + report("lib", fresh))
        val scope = passed.scope
        verify(passed.state == CheckState.PASSED && passed.tests == 2 && scope?.partial == true &&
            "仅" in passed.summary && ":lib:test" in scope.details)
        verify(launch(command, appTask + report("lib", fresh)).state == CheckState.COMPLETED)
        for (status in listOf("SKIPPED", "NO-SOURCE", "UP-TO-DATE", "FROM-CACHE"))
            verify(launch(command, "echo '> Task :app:test $status'\n" + appXml).state != CheckState.PASSED)
        for (xml in listOf(empty, skipped)) {
            val none = launch(command, appTask + report("app", xml))
            verify(none.state == CheckState.NO_TESTS && none.tests == 0)
        }
        val compile = RunCommand("./gradlew", listOf(":app:compileJava"))
        val compiled = launch(compile, "echo '> Task :app:compileJava'\n" + appXml)
        verify(compiled.state == CheckState.COMPILED && compiled.tests == null)
        val once = launch(command, appTask + appXml)
        verify(once.state == CheckState.PASSED && once.tests == 1)
        verify(launch(command, appTask).state == CheckState.COMPLETED)
        huge.deleteExisting()
        verify(image().scope.omitted.isEmpty())
        val files = root.resolve("bulk/src/main/resources")
        repeat(8001) { files.resolve("asset-$it").createFile() }
        val many = image()
        verify(many.scope.omitted == listOf(":bulk") && many.size < 30)
        verify(cache.listDirectoryEntries().isEmpty())
    } finally {
        base.toFile().deleteRecursively()
    }
}
