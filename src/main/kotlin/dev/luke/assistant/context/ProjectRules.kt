package dev.luke.assistant

import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ProjectRule(val path: String, val file: VirtualFile, val document: Document,
                           val text: String, private val stamp: Long, private val disk: DiskVersion) {
    val directory = path.substringBeforeLast('/', "")
    fun covers(paths: Collection<String>) = directory.isEmpty() || paths.any { it.startsWith("$directory/") }
    suspend fun verify(files: ProjectFiles) {
        if (!files.inProject(file) || files.relative(file) != path || disk != DiskVersion.of(file) ||
            document.modificationStamp != stamp || document.immutableCharSequence.toString() != text)
            throw ServiceProblem("项目规则已变化或被排除，请在更多菜单中重新审阅或停用。")
    }
}

// Rules can supply context after review. They never change the runner's authorization policy.
@Service(Service.Level.PROJECT)
internal class ProjectRules(private val project: Project) {
    @Volatile var approved: List<ProjectRule> = emptyList()
        private set

    fun clear() { approved = emptyList() }

    suspend fun discover(): List<ProjectRule> = withContext(Dispatchers.IO) {
        val files = ProjectFiles(project, project.policy())
        val candidates = readAction {
            val result = mutableListOf<VirtualFile>()
            ProjectFileIndex.getInstance(project).iterateContent { file ->
                if (file.name.equals("AGENTS.md", ignoreCase = true) && file.isInLocalFileSystem &&
                    file.toNioPath().startsWith(files.root)) result += file
                true
            }
            result
        }
        candidates.mapNotNull { file ->
            if (!files.inProject(file) || file.fileType.isBinary) return@mapNotNull null
            val path = files.relative(file)
            if (file.length > 65536 || path.any(Char::isISOControl))
                throw ServiceProblem("规则文件过大或路径无效，请检查 AGENTS.md。")
            val disk = DiskVersion.capture(file)
            readAction {
                val doc = FileDocumentManager.getInstance().getDocument(file)
                    ?: throw ServiceProblem("无法读取项目规则，请检查文件格式。")
                ProjectRule(path, file, doc, doc.text, doc.modificationStamp, disk)
            }
        }.sortedWith(compareBy({ it.directory.count { c -> c == '/' } }, { it.path }))
    }

    suspend fun approve(selected: List<ProjectRule>) = withContext(Dispatchers.IO) {
        val files = ProjectFiles(project, project.policy())
        selected.forEach { it.verify(files) }
        approved = selected.toList()
    }

    suspend fun validate(snapshot: List<ProjectRule>, paths: Set<String>) {
        if (snapshot !== approved) throw ServiceProblem("项目规则授权已改变，请重新发送。")
        if (paths.isEmpty()) return
        val fresh = ProjectFiles(project, project.policy())
        snapshot.filter { it.path in paths }.forEach { it.verify(fresh) }
    }
}
