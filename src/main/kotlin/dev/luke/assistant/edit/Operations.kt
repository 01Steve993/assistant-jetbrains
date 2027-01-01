package dev.luke.assistant

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.Files
import java.nio.file.Path

enum class Operation(val label: String, val mark: String) {
    MODIFY("修改", "M"), CREATE("新建", "A"), RENAME("重命名", "R"), MOVE("移动", "→"), DELETE("删除", "D")
}

fun destination(project: Project, privacy: Privacy, path: String): Boolean {
    val dest = privacy.destination(path) ?: return false
    val name = dest.fileName.toString()
    val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
    // PyCharm can read Java/Kotlin text even when the suffix alone resolves to UNKNOWN (binary).
    if (type.isBinary && !(type == FileTypes.UNKNOWN && name.substringAfterLast('.') in setOf("kt", "kts", "java", "py")))
        return false
    val parent = generateSequence(dest.parent) { it.parent }.firstOrNull { Files.exists(it) } ?: return false
    val vf = LocalFileSystem.getInstance().findFileByNioFile(parent) ?: return false
    return vf.isDirectory && vf.isWritable && ProjectFileIndex.getInstance(project).isInContent(vf)
}

internal class UnreadEditSource : ServiceProblem("模型引用了未读取的文件，未写入。")

suspend fun buildProposal(files: ProjectFiles, sources: Map<String, Source>, result: JsonObject): Proposal? {
    fun invalid(): Nothing = throw ServiceProblem("文件操作无效、冲突或超出允许范围，未写入。")
    if (result.keySet().any { it !in setOf("edits","summary") }) invalid()
    val ops = result["edits"]?.takeIf { it.isJsonArray }?.asJsonArray ?: invalid()
    if (ops.size() > 200) invalid()
    val modifications = JsonArray()
    val paths = mutableMapOf<String, Pair<Operation, String>>()
    val groups = mutableMapOf<String, String>()
    val created = mutableListOf<FileChange>()
    val privacy = Privacy(files.root, files.policy.exclusions)
    val names = mutableSetOf<String>()
    var unread = false
    for (item in ops) {
        val obj = item.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
        fun value(k: String): String {
            val s = obj[k]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.replace("\r\n","\n") ?: invalid()
            if ('\u0000' in s || '\r' in s) invalid()
            return s
        }
        val op = Operation.entries.find { it.name.lowercase() == value("op") } ?: invalid()
        val fields = when (op) {
            Operation.MODIFY -> setOf("id","before","after")
            Operation.DELETE -> setOf("id")
            Operation.CREATE -> setOf("path","after")
            else -> setOf("id","path")
        }
        if (obj.keySet() - setOf("op","group") != fields) throw ServiceProblem("模型返回的文件操作字段不匹配。")
        val group = if (obj.has("group")) value("group").takeIf { it.isNotBlank() } else null
        val path = if ("path" in fields) value("path") else ""
        if ("path" in fields && (!names.add(path.lowercase()) || !readAction { destination(files.project, privacy, path) })) invalid()
        if (op == Operation.CREATE) {
            val body = value("after")
            if (body.length > 200000) invalid()
            created += FileChange(null, path, listOf(Part(0,0,body)), op, path, group)
            continue
        }
        val id = value("id")
        val source = sources[id]?.takeIf { it.ranges.isNotEmpty() }
        if (source == null) {
            if (op != Operation.MODIFY || !id.matches(Regex("F[1-9][0-9]*"))) invalid()
            unread = true
            continue
        }
        if (group != null && groups.put(id, group)?.let { it != group } == true) invalid()
        if (op == Operation.MODIFY) {
            modifications.add(obj.deepCopy().apply { remove("op"); remove("group") })
        } else {
            if (paths.put(id, op to path) != null) invalid()
            if (op == Operation.RENAME && Path.of(source.path).parent != Path.of(path).parent) invalid()
        }
    }
    if (unread) {
        if (paths.isNotEmpty() || created.isNotEmpty()) invalid()
        throw UnreadEditSource()
    }
    if (names.any { child -> names.any { it != child && child.startsWith("$it/") } }) invalid()
    val texts = if (modifications.size() == 0) emptyMap() else Edits.parse(
        JsonObject().apply { add("edits", modifications) }.toString(),
        sources.values.map { Editable(it.id, it.path, it.target.snap.text) }, sources.mapValues { it.value.ranges })
    val changes = sources.values.mapNotNull { src ->
        val t = src.target
        val before = t.snap.text
        val (op, path) = paths[src.id] ?: (Operation.MODIFY to src.path)
        val revised = texts[src.id]
        if (op == Operation.MODIFY && revised == null) return@mapNotNull null
        if (op == Operation.DELETE && revised != null) invalid()
        if (!privacy.allows(t.file.toNioPath())) throw ServiceProblem("文件已被排除 · " + src.path)
        readAction { t.conflict(files.project) }?.let { throw ServiceProblem(it + " · " + src.path) }
        val after = if (op == Operation.DELETE) "" else revised ?: before
        val parts = if (op == Operation.MODIFY) segments(before, after) else listOf(Part(0, before.length, after))
        FileChange(t, src.path, parts, op, path, groups[src.id])
    } + created
    if (changes.size > 12) throw ServiceProblem("一次最多审阅 12 个文件，请拆分任务。")
    return changes.takeIf { it.isNotEmpty() }?.let { Proposal(it) }
}

internal class FileBatch(private val root: VirtualFile) {
    private val inverse = ArrayDeque<() -> Unit>()

    private fun parent(name: String): VirtualFile {
        var dir = root
        for (part in name.split('/').dropLast(1)) {
            val child = dir.findChild(part) ?: dir.createChildDirectory(this, part).also { made ->
                inverse.addFirst { if (made.isValid && made.children.isEmpty()) made.delete(this) }
            }
            check(child.isDirectory && !child.`is`(com.intellij.openapi.vfs.VFileProperty.SYMLINK))
            dir = child
        }
        return dir
    }

    fun apply(f: FileChange, parts: List<Part>) {
        if (f.op == Operation.CREATE) {
            val dest = parent(f.path)
            val name = f.path.substringAfterLast('/')
            check(Files.notExists(dest.toNioPath().resolve(name), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            val created = dest.createChildData(this, name)
            inverse.addFirst { created.delete(this) }
            created.setBinaryContent(parts.single().replacement.toByteArray())
            return
        }
        val target = checkNotNull(f.target)
        val file = target.file
        val doc = target.document
        val before = f.content()
        check(doc.modificationStamp == f.stamp && doc.text == before)
        if (f.op == Operation.DELETE) {
            val dir = file.parent
            val name = file.name
            val bytes = file.contentsToByteArray()
            file.delete(this)
            inverse.addFirst { dir.createChildData(this, name).setBinaryContent(bytes) }
            return
        }
        if (f.op != Operation.MODIFY) {
            val dir = file.parent
            val name = file.name
            val dest = parent(f.destination)
            val newName = f.destination.substringAfterLast('/')
            check(Files.notExists(dest.toNioPath().resolve(newName), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            if (dest != dir) {
                check(Files.notExists(dest.toNioPath().resolve(name), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                file.move(this, dest)
                inverse.addFirst { file.move(this, dir) }
            }
            if (newName != name) {
                file.rename(this, newName)
                inverse.addFirst { file.rename(this, name) }
            }
        }
        inverse.addFirst {
            if (doc.text != before) doc.replaceString(0, doc.textLength, before)
            f.stamp = doc.modificationStamp
        }
        for (part in parts.sortedByDescending { it.start }) {
            val shift = f.parts.filter { it.decision == Decision.ACCEPTED && it.start < part.start }
                .sumOf { it.replacement.length - (it.end - it.start) }
            if (doc.text.substring(part.start + shift, part.end + shift) != part.replacement)
                doc.replaceString(part.start + shift, part.end + shift, part.replacement)
        }
        check(doc.text == f.content(parts))
    }

    fun rollback() {
        var error: Exception? = null
        for (undo in inverse) try { undo() } catch (ex: Exception) { error = ex }
        if (error != null) throw ServiceProblem("回退未完成，请检查本地历史记录。")
    }
}
