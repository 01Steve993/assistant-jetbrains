package dev.luke.assistant

import java.io.IOException
import java.nio.file.*
import java.nio.file.FileVisitResult.*
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

private const val MAX_BYTES = 64 * 1024 * 1024
private const val MAX_FILES = 8000

internal fun fingerprint(vararg parts: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    parts.forEach { digest.update(it.toByteArray()); digest.update(0) }
    return HexFormat.of().formatHex(digest.digest())
}

private fun stamp(path: Path) = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
private fun relative(base: Path, path: Path) = base.relativize(path).joinToString("/")

/** Files allowed for this run only. No links or shared writable files between the two trees. */
internal class ProjectImage private constructor(
    val root: Path, private val files: Map<String, ByteArray>, private val tools: Set<String>,
    val version: String, val modified: Boolean
) {
    val size get() = files.size
    fun contains(path: String) = path in files

    // Treat terminal text as untrusted. Return only locations backed by this exact materialized input.
    fun locations(work: Path, cwd: Path, output: String): List<String> {
        val result = linkedSetOf<String>()
        for (row in output.lineSequence()) {
            val match = pythonError.find(row.trim()) ?: compilerError.find(row.trim()) ?: continue
            val (raw, index) = match.destructured
            val number = index.toIntOrNull() ?: continue
            if (number <= 0 || '\u0000' in raw || ".." in raw) continue
            val source = try { cwd.resolve(raw).normalize() } catch (_: InvalidPathException) { continue }
            if (!source.startsWith(work)) continue
            val candidate = relative(work, source)
            val name = if (candidate in files) candidate else if (raw.startsWith("src/"))
                files.keys.singleOrNull { it.endsWith("/$raw") } ?: continue else continue
            val bytes = files.getValue(name)
            if (bytes.size > 800_000 || name.any { it.isISOControl() || it in "`<>" }) continue
            if (number <= 1 + bytes.count { it == 10.toByte() }) result += "$name:$number"
            if (result.size == 5) break
        }
        return result.toList()
    }

    fun writeTo(copy: Path) {
        if (!copy.isAbsolute || copy.parent?.toRealPath() != copy.parent)
            throw IOException("临时目录已变化。")
        Files.createDirectory(copy)
        for ((name, data) in files) {
            val item = copy.resolve(name)
            if (name.split('/').any { it.isEmpty() || it == "." || it == ".." || '\\' in it } ||
                !item.startsWith(copy) || item.normalize() != item || relative(copy, item) != name)
                throw IOException("复制文件的相对路径无效。")
            var parent = copy
            for (part in copy.relativize(item.parent)) {
                if (part.toString().isEmpty()) continue
                parent = parent.resolve(part)
                if (Files.notExists(parent, NOFOLLOW_LINKS)) Files.createDirectory(parent)
                if (!Files.isDirectory(parent, NOFOLLOW_LINKS) || parent.toRealPath() != parent)
                    throw IOException("复制文件时目录已变化。")
            }
            Files.write(item, data, StandardOpenOption.CREATE_NEW, NOFOLLOW_LINKS)
            if (name in tools && !item.toFile().setExecutable(true, true)) throw IOException("无法设置程序执行权限。")
        }
    }

    fun matches(copy: Path, beforeRun: Boolean): Boolean {
        if (beforeRun) {
            Files.walk(copy).use { tree ->
                if (tree.anyMatch { node ->
                        Files.isSymbolicLink(node) ||
                            (!Files.isDirectory(node, NOFOLLOW_LINKS) && relative(copy, node) !in files)
                    }) return false
            }
        }
        return files.all { (name, data) ->
            val path = copy.resolve(name)
            Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path && Files.size(path) == data.size.toLong() &&
                ("unix" !in path.fileSystem.supportedFileAttributeViews() || Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) == 1) &&
                (name in tools) == Files.isExecutable(path) &&
                Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(data.size + 1) }.contentEquals(data)
        }
    }

    companion object {
        private val pythonError = Regex("""^File "([^"]{1,1024})", line (\d{1,6})\b""")
        private val compilerError = Regex("""^(?:e: )?(?:file://)?(.{1,1024}?\.(?:kt|kts|java|py)):(\d{1,6})[: ]""")

        fun capture(
            project: Path, exclusions: String = "", buffers: Map<String, ByteArray> = emptyMap(),
            changes: Map<String, ByteArray?> = emptyMap(), moves: Map<String, String> = emptyMap(),
            included: (Path) -> Boolean = { true },
            checkActive: () -> Unit = {}
        ): ProjectImage {
            val root = project.toRealPath()
            val privacy = Privacy(root, exclusions)
            val files = sortedMapOf<String, ByteArray>()
            val tools = mutableSetOf<String>()
            val disk = sortedMapOf<String, String>()
            var total = 0L
            fun checkSize() {
                if (total > MAX_BYTES || files.size > MAX_FILES)
                    throw ServiceProblem("验证工程超过 8,000 个文件或 64 MiB，请缩小工程或调整排除规则。")
            }
            if (Files.exists(root.resolve(".noai"), NOFOLLOW_LINKS)) throw ServiceProblem("当前工程已禁止访问。")
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    checkActive()
                    return if (dir == root || privacy.canDescend(dir)) CONTINUE else SKIP_SUBTREE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    checkActive()
                    if (!attrs.isRegularFile || !included(file) || !privacy.allows(file)) return CONTINUE
                    total += attrs.size()
                    checkSize()
                    val name = relative(root, file)
                    if (root.resolve(name) != file || name in files) throw ServiceProblem("验证路径不能唯一映射。")
                    val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(attrs.size().toInt() + 1) }
                    val current = stamp(file)
                    if (attrs.size() != bytes.size.toLong() || attrs.lastModifiedTime() != current.lastModifiedTime() ||
                        attrs.fileKey() != current.fileKey() || file.toRealPath() != file)
                        throw ServiceProblem("复制期间文件发生变化，请重新验证。")
                    disk[name] = "${attrs.fileKey()}:${attrs.lastModifiedTime()}:${sha(bytes)}"
                    if (Files.isExecutable(file)) tools += name
                    files[name] = bytes
                    return CONTINUE
                }
            })
            fun overlay(name: String, bytes: ByteArray?) {
                val old = files[name]
                if (old == null && (bytes == null || privacy.destination(name) == null))
                    throw ServiceProblem("验证目标无效或已被排除。")
                total += (bytes?.size ?: 0) - (old?.size ?: 0)
                if (bytes == null) {
                    files.remove(name)
                    tools.remove(name)
                } else files[name] = bytes.copyOf()
                checkSize()
            }
            for ((name, bytes) in buffers) {
                if (name !in files) throw ServiceProblem("未保存文档不在可验证的文件范围内。")
                overlay(name, bytes)
            }
            val executables = moves.filterKeys { it in tools }.values
            changes.forEach(::overlay)
            tools.addAll(executables)
            val paths = files.keys.mapTo(hashSetOf()) { it.lowercase() }
            if (paths.size != files.size || paths.any { name ->
                    name.indices.any { name[it] == '/' && name.substring(0, it) in paths }
                }) throw ServiceProblem("验证目标存在同名文件或目录冲突。")
            val digest = MessageDigest.getInstance("SHA-256")
            fun add(part: String) { digest.update(part.toByteArray()); digest.update(0) }
            add(root.toString())
            add(exclusions)
            for ((name, id) in disk) { add(name); add(id) }
            for ((name, bytes) in buffers.toSortedMap()) { add(name); add(sha(bytes)) }
            for ((name, bytes) in files) {
                add(name)
                add((name in tools).toString())
                add(sha(bytes))
            }
            val version = HexFormat.of().formatHex(digest.digest())
            return ProjectImage(root, files, tools, version, buffers.isNotEmpty() || changes.isNotEmpty())
        }

        private fun sha(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}

/** Cleanup is restricted to our live lease. A stale marker is never authority to delete a directory. */
internal class RunDirectory(cache: Path) : AutoCloseable {
    val dir: Path
    private val identity: Any?
    private val token = UUID.randomUUID().toString()
    private val marker get() = dir.resolve(".codetwill-run")

    init {
        Files.createDirectories(cache)
        val root = cache.toRealPath()
        val permissions = if ("posix" in root.fileSystem.supportedFileAttributeViews())
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))) else emptyArray()
        dir = Files.createTempDirectory(root, "run-", *permissions)
        identity = stamp(dir).fileKey()
        try {
            Files.writeString(marker, token, StandardOpenOption.CREATE_NEW)
        } catch (failure: IOException) {
            Files.deleteIfExists(dir)
            throw failure
        }
    }

    override fun close() {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || dir.toRealPath() != dir || stamp(dir).fileKey() != identity ||
            !Files.isRegularFile(marker, NOFOLLOW_LINKS) || Files.size(marker) != token.length.toLong() ||
            Files.readString(marker) != token) throw IOException("无法确认临时目录归属，请手动检查。")
        Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (file != marker) Files.delete(file)
                return CONTINUE
            }
            override fun postVisitDirectory(folder: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                if (folder == dir) Files.delete(marker)
                Files.delete(folder)
                return CONTINUE
            }
        })
    }

    companion object {
        fun leftovers(cache: Path): List<Path> {
            if (!Files.isDirectory(cache, NOFOLLOW_LINKS)) return emptyList()
            return Files.newDirectoryStream(cache, "run-*").use { dirs ->
                dirs.filter { Files.isDirectory(it, NOFOLLOW_LINKS) &&
                    Files.isRegularFile(it.resolve(".codetwill-run"), NOFOLLOW_LINKS) }
            }
        }
    }
}
