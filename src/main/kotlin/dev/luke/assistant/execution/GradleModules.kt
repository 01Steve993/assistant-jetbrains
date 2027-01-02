package dev.luke.assistant

import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal val gradleScripts = setOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts")
private val moduleName = Regex(""":?[\w-][\w.-]*(?::[\w-][\w.-]*)*""")
private fun String.folder() = removePrefix(":").replace(':', '/')
private fun configuration(): Nothing = throw ServiceProblem(
    "工程过大，无法静态确认 Gradle 配置及模块依赖。仅支持默认目录和显式声明的模块，未运行验证。")
private fun excludedInput(): Nothing = throw ServiceProblem(
    "模块源码、测试或构建输入被排除、未纳入项目或包含链接，无法生成完整副本。")

/** Keep the settings file, every declared project and every build script unchanged. Only omit
 * conventional src/ trees outside the requested tasks' transitive project dependencies. */
internal class GradleModules private constructor(
    val tasks: List<String>, val sources: List<String>, val omitted: List<String>,
    private val scripts: Map<String, ByteArray>, private val catalogs: Set<String>
) {
    private val skipped = omitted.mapTo(hashSetOf()) { it.folder() + "/src" }

    fun includes(name: String): Boolean = name !in skipped &&
        ("/src/" !in name || name.substringBefore("/src/") + "/src" !in skipped)

    fun excluded(name: String) {
        val leaf = name.substringAfterLast('/')
        if ("/src/" !in name && (Privacy.ignoresDirectory(leaf) || leaf in setOf(".aiignore", ".gitignore"))) return
        if (leaf == "src" || "/src/" in name || name.startsWith("src/") ||
            leaf in gradleScripts || leaf == "gradle.properties" ||
            name.substringBefore('/') in setOf("gradle", "buildSrc", "build-logic") ||
            leaf == "libs" || "/libs/" in name || leaf == ".noai") excludedInput()
    }

    fun validate(files: Map<String, ByteArray>) {
        if (!files.keys.containsAll(catalogs)) configuration()
        if (scripts.any { (name, data) -> !data.contentEquals(files[name]) } ||
            files.keys.any { !includes(it) }) throw ServiceProblem("模块配置或验证范围已变化，请重新验证。")
    }

    companion object {
        fun plan(
            root: Path, command: RunCommand, privacy: Privacy, indexed: Set<String>?,
            buffers: Map<String, ByteArray>, changes: Map<String, ByteArray?>, affected: Set<String>,
            checkActive: () -> Unit
        ): GradleModules {
            val tasks = command.gradleTasks
            val targets = tasks.map { it.substringBeforeLast(':', "") }
            if (command.kind !in setOf(CheckKind.GRADLE, CheckKind.COMPILE) || command.cwd != "." ||
                targets.isEmpty() || targets.any { !it.startsWith(':') || !moduleName.matches(it) })
                throw ServiceProblem("工程超过 8,000 个文件或 64 MiB，请从根目录指定明确的 Gradle 模块任务，例如 :app:test。")

            val scripts = mutableMapOf<String, ByteArray>()
            var remaining = 4 * 1024 * 1024
            fun script(base: String): List<String>? {
                checkActive()
                val variants = listOf("$base.gradle", "$base.gradle.kts").filter { name ->
                    name in changes || !Files.notExists(root.resolve(name), NOFOLLOW_LINKS)
                }
                if (variants.isEmpty()) return null
                val name = variants.singleOrNull() ?: configuration()
                val path = root.resolve(name)
                if ((indexed != null && name !in indexed) || !privacy.allows(path)) excludedInput()
                val limit = minOf(remaining, 256 * 1024)
                val data = if (name in changes) changes[name] ?: configuration() else buffers[name]
                    ?: Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
                if (data.size > limit) configuration()
                scripts[name] = data
                remaining -= data.size
                return tokens(data)
            }

            val catalogs = mutableSetOf<String>()
            val modules = declaredModules(script("settings") ?: configuration(), catalogs)
            if (!modules.containsAll(targets))
                throw ServiceProblem("指定的 Gradle 任务无法对应到已声明的模块，未运行验证。")
            val deps = mutableMapOf<String, Set<String>>()
            if (script("build")?.let(::dependencies)?.isNotEmpty() == true) configuration()
            val implicit = mutableSetOf<String>()
            for (module in modules) {
                // Gradle also evaluates parents introduced by an include such as ":data:base".
                var parent = module.substringBeforeLast(':')
                while (parent.isNotEmpty() && parent !in modules && implicit.add(parent)) {
                    if (script(parent.folder() + "/build") != null) configuration()
                    parent = parent.substringBeforeLast(':')
                }
                val build = script(module.folder() + "/build") ?: configuration()
                val refs = dependencies(build)
                if (!modules.containsAll(refs)) configuration()
                deps[module] = refs
            }
            val sources = sortedSetOf<String>()
            val queue = ArrayDeque(targets)
            while (queue.isNotEmpty()) {
                val module = queue.removeFirst()
                if (sources.add(module)) queue.addAll(deps.getValue(module))
            }
            val omitted = (modules - sources).sorted()
            if (omitted.isEmpty()) throw ServiceProblem("所选模块及其依赖覆盖整个工程，仍超过 8,000 个文件或 64 MiB。")
            val plan = GradleModules(tasks, sources.toList(), omitted, scripts, catalogs)
            for (name in affected + changes.keys + buffers.keys) {
                if (name == "gradle/wrapper/gradle-wrapper.properties" && command.program == "gradle") configuration()
                val owner = ":" + name.substringBefore("/src/", name.substringBeforeLast('/', "")).replace('/', ':')
                if (name !in gradleScripts && !name.startsWith("gradle/") && owner !in sources)
                    throw ServiceProblem("部分修改或未保存文档不在模块任务的验证范围内，未运行验证。")
            }
            return plan
        }
    }
}

// Deliberately small declarative subset. Reject unknown syntax instead of inferring a graph from
// a few regex matches in an executable Gradle script. Quoted text and comments stay separate.
private val token = Regex("""\s+|//[^\r\n]*|/\*[\s\S]*?\*/|"[^"\\\r\n$]*"|'[^'\\\r\n$]*'|[\w.]+|\x60java-library\x60|[,:=(){};]""")
private fun tokens(bytes: ByteArray): List<String> {
    val text = try { bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF") }
        catch (_: CharacterCodingException) { configuration() }
    val result = mutableListOf<String>()
    var offset = 0
    while (offset < text.length) {
        val part = token.matchAt(text, offset)?.value ?: configuration()
        if (part.startsWith("/*") && part.indexOf("/*", 2) >= 0) configuration()
        if (!part.first().isWhitespace() && !part.startsWith('/') && part != ";") result += part
        offset += part.length
    }
    return result
}

private fun String?.literal(): String {
    if (this == null || first() !in "'\"") configuration()
    return substring(1, lastIndex)
}

private val repositoryTokens = setOf("repositories", "mavenCentral", "google", "gradlePluginPortal",
    "repositoriesMode.set", "RepositoriesMode.FAIL_ON_PROJECT_REPOS", "RepositoriesMode.PREFER_SETTINGS",
    "RepositoriesMode.PREFER_PROJECT", "versionCatalogs", "create", "from", "files", "(", ")")

private fun declaredModules(tokens: List<String>, catalogs: MutableSet<String>): Set<String> {
    val modules = linkedSetOf<String>()
    var i = 0
    fun take(value: String): Boolean {
        if (tokens.getOrNull(i) != value) return false
        i++
        return true
    }
    while (i < tokens.size) {
        if (take("rootProject.name") && take("=")) {
            tokens.getOrNull(i++).literal()
            continue
        }
        if (take("pluginManagement") || take("dependencyResolutionManagement")) {
            if (!take("{")) configuration()
            var depth = 1
            while (depth > 0) {
                val word = tokens.getOrNull(i++) ?: configuration()
                when (word) {
                    "{" -> depth++
                    "}" -> depth--
                    in repositoryTokens -> Unit
                    else -> {
                        val value = word.literal()
                        if ("/" in value) {
                            if (!value.startsWith("gradle/") || !value.endsWith(".toml") || ".." in value) configuration()
                            catalogs += value
                        }
                    }
                }
            }
            continue
        }
        if (!take("include")) configuration()
        val parens = take("(")
        do {
            val path = tokens.getOrNull(i++).literal()
            if (!moduleName.matches(path) || path.length > 240 || ".." in path || modules.size >= 512) configuration()
            modules += ":" + path.removePrefix(":")
        } while (take(",") && tokens.getOrNull(i) != ")")
        if (parens && !take(")")) configuration()
    }
    if (modules.any { "src" in it.folder().split('/') } ||
        modules.map { it.lowercase() }.distinct().size != modules.size) configuration()
    return modules
}

private val standardPlugins = setOf("java", "java-library", "application", "org.gradle.java", "org.gradle.java-library",
    "org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin.android", "com.android.application", "com.android.library")

private val declarative = setOf("plugins", "version", "false", "true",
    "java", "javaLibrary", "\u0060java-library\u0060", "kotlin", "repositories", "mavenCentral", "google",
    "dependencies", "implementation", "api", "compileOnly", "runtimeOnly", "testImplementation",
    "testCompileOnly", "testRuntimeOnly", "platform", "files", "test", "tasks.test", "useJUnit", "useJUnitPlatform",
    "allprojects", "subprojects", "group", "description", "(", ")", "{", "}", ",", "=")

private fun dependencies(tokens: List<String>): Set<String> {
    val refs = mutableSetOf<String>()
    var i = 0
    while (i < tokens.size) {
        val word = tokens[i++]
        if (word == "id") {
            val plugin = tokens.getOrNull(if (tokens.getOrNull(i) == "(") i + 1 else i).literal()
            if (plugin !in standardPlugins) configuration()
        } else if (word == "apply") {
            if (tokens.getOrNull(i) != "false") configuration()
        } else if (word == "project") {
            if (tokens.getOrNull(i++) != "(") configuration()
            if (tokens.getOrNull(i) == "path") {
                i++
                if (tokens.getOrNull(i++) !in listOf("=", ":")) configuration()
            }
            val path = tokens.getOrNull(i++).literal()
            if (!path.startsWith(':') || !moduleName.matches(path) || tokens.getOrNull(i++) != ")") configuration()
            refs += path
        } else if (word.first() in "'\"") {
            val value = word.literal()
            if ("/" in value && (!value.startsWith("libs/") || ".." in value)) configuration()
        } else if (word !in declarative && !word.startsWith("libs.")) configuration()
    }
    return refs
}
