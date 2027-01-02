package dev.luke.assistant

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.ui.Messages as Dialogs
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

data class DiskVersion(val modified: java.nio.file.attribute.FileTime, val bytes: Long, val identity: Any?) {
    companion object {
        fun capture(file: VirtualFile): DiskVersion = of(file).also {
            if (it.bytes != file.length || it.modified.toMillis() != file.timeStamp)
                throw ServiceProblem("磁盘与 IDE 中的文件版本不一致，请刷新后重试。")
        }
        fun of(file: VirtualFile): DiskVersion {
            val a = Files.readAttributes(file.toNioPath(), BasicFileAttributes::class.java)
            return DiskVersion(a.lastModifiedTime(), a.size(), a.fileKey())
        }
    }
}

data class Target(val file: VirtualFile, val document: Document, val snap: Snapshot, val disk: DiskVersion,
                  val currentOnly: Boolean = true) {
    fun valid(project: Project, stamp: Long = snap.stamp, expected: String = snap.text) =
        conflict(project, stamp, expected) == null

    fun conflict(project: Project, stamp: Long = snap.stamp, expected: String = snap.text): String? {
        if (project.isDisposed || !file.isValid || file.path != snap.file) return "文件已移动"
        if (!file.isWritable || !document.isWritable) return "文件只读"
        if (document.modificationStamp != stamp || document.text != expected) return "文档版本已变化"
        val manager = FileDocumentManager.getInstance()
        if (manager.getFile(document) != file || !ProjectFileIndex.getInstance(project).isInContent(file)) return "文件不在项目中"
        val actual = DiskVersion.of(file)
        if (actual != disk) {
            // An IDE save of a previously accepted segment must not invalidate the remaining ones.
            if (disk.identity != actual.identity || manager.isDocumentUnsaved(document) ||
                actual.bytes > 2000000L || Files.readString(file.toNioPath(), file.charset)
                    .removePrefix("\uFEFF").replace("\r\n","\n") != expected) return "磁盘内容已变化"
        }
        if (!currentOnly) return null
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        if (editor?.document !== document) return "编辑器已切换"
        if (stamp != snap.stamp) return null
        val selection = editor.selectionModel
        val same = if (selection.hasSelection()) selection.selectionStart == snap.start && selection.selectionEnd == snap.end
            else snap.start == 0 && snap.end == document.textLength
        return if (same) null else "选区已变化"
    }
}


class FileChange(val target: Target?, val path: String, val parts: List<Part>, val op: Operation = Operation.MODIFY,
                 val destination: String = path, val group: String? = null) {
    val original = target?.snap?.text.orEmpty()
    var stamp = target?.snap?.stamp ?: 0L
        internal set
    val pending get() = parts.filter { it.decision == Decision.PENDING }
    val label get() = if (destination.isBlank() || destination == path) path else "$path → $destination"
    fun content(extra: Collection<Part> = emptyList()): String = render(original,
        parts.filter { it.decision == Decision.ACCEPTED || it in extra })
    fun line(part: Part) = original.take(part.start).count { it == '\n' } + 1
    override fun toString() = "${op.mark}  $label   ·   ${pending.size}/${parts.size} 待审"
    fun delta(): Pair<Int,Int> {
        fun rows(text: String) = text.count { it == '\n' } + if (text.isNotEmpty() && !text.endsWith("\n")) 1 else 0
        val changes = if (op != Operation.MODIFY && pending.isNotEmpty()) segments(original, pending.single().replacement) else pending
        return changes.sumOf { rows(it.replacement) } to changes.sumOf { rows(original.substring(it.start,it.end)) }
    }
}

class Proposal(val files: List<FileChange>, private val canApply: (() -> Boolean)? = null) {
    init {
        require(files.isNotEmpty() && files.map { it.path }.distinct().size == files.size)
        require(files.all { it.parts.isNotEmpty() })
    }
    private val listeners = mutableSetOf<() -> Unit>()
    fun listen(listener: () -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }
    internal var verifying = false
    var active = true
        private set
    fun invalidate() {
        active = false
        notifyViews()
        listeners.clear()
    }
    private fun notifyViews() { listeners.toList().forEach { it() } }
    val count get() = files.sumOf { it.pending.size }
    val accepted get() = files.sumOf { f -> f.parts.count { it.decision == Decision.ACCEPTED } }
    val rejected get() = files.sumOf { f -> f.parts.count { it.decision == Decision.REJECTED } }
    var error = ""
        private set

    private fun related(a: FileChange, b: FileChange): Boolean {
        if (a.group != null && a.group == b.group) return true
        fun references(source: FileChange, other: FileChange): Boolean {
            if (source.op == Operation.MODIFY) return false
            val names = listOf(source.path, source.destination).filter { it.isNotBlank() }.map {
                it.substringAfterLast('/').substringBeforeLast('.')
            }
            return other.parts.any { part ->
                names.any { word -> word.isNotEmpty() && (word in part.replacement || word in other.original.substring(part.start, part.end)) }
            }
        }
        return references(a,b) || references(b,a)
    }
    fun decide(project: Project, accept: Boolean, file: FileChange? = null, part: Part? = null,
               confirm: (String) -> Boolean = { message ->
                   Dialogs.showYesNoDialog(project, message, "CodeTwill · 确认文件操作", "确认", "取消",
                       Dialogs.getWarningIcon()) == Dialogs.YES
               }): Boolean {
        error = ""
        if (verifying) { error = "正在验证，请先停止验证或等待完成。"; return false }
        if (!active || (part != null && (file == null || file.op != Operation.MODIFY))) return false
        val chosen = files.filter { file == null || it === file }
            .associateWith { f -> f.pending.filter { part == null || it === part } }
            .filterValues { it.isNotEmpty() }
        if (chosen.isEmpty()) return false
        val pending = files.filter { it.pending.isNotEmpty() }
        if (file != null && pending.any { it !== file && related(file, it) }) {
            error = "涉及关联文件，请一并处理相关改动。"
            return false
        }
        if (!accept) {
            chosen.values.flatten().forEach { it.decision = Decision.REJECTED }
            notifyViews()
            return true
        }
        val root = project.basePath ?: return false
        val before = chosen.keys.associateWith { it.content() }
        fun safe(): Boolean {
            if (project.isDisposed || !project.policy().enabled || canApply?.invoke() == false) return false
            val privacy = Privacy(Path.of(root), project.policy().exclusions)
            return chosen.keys.all { f ->
                val t = f.target
                (t == null || (privacy.allows(t.file.toNioPath()) && t.valid(project, f.stamp, before.getValue(f)) &&
                   (f.op != Operation.DELETE || !FileDocumentManager.getInstance().isDocumentUnsaved(t.document)))) &&
                    (f.op == Operation.MODIFY || f.op == Operation.DELETE || destination(project, privacy, f.destination))
            }
        }
        val deleted = chosen.keys.filter { it.op == Operation.DELETE }
        if (deleted.isNotEmpty() && !confirm("以下文件将被删除。确认采纳本批操作？\n\n" + deleted.joinToString("\n") { it.path })) {
            error = "已取消，本批未写入。"
            return false
        }
        if (!safe()) return false
        val transaction = FileBatch(LocalFileSystem.getInstance().findFileByPath(root) ?: return false)
        var written = false
        val command = WriteCommandAction.writeCommandAction(project).withName("CodeTwill · 采纳修改")
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)
        if (chosen.keys.any { it.op != Operation.MODIFY }) command.withGlobalUndo()
        command.run<RuntimeException> {
            if (!safe()) return@run
            try {
                for ((f, parts) in chosen.entries.sortedBy { it.key.op == Operation.DELETE }) transaction.apply(f, parts)
                chosen.forEach { (f, changes) ->
                    changes.forEach { it.decision = Decision.ACCEPTED }
                    f.stamp = f.target?.document?.modificationStamp ?: 0
                }
                written = true
            } catch (ex: Exception) {
                transaction.rollback()
                throw ex
            }
        }
        if (written) notifyViews()
        return written
    }
}
