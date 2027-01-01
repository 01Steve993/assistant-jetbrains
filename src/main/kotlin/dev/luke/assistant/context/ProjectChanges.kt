package dev.luke.assistant

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

// A cheap invalidation signal. Actual reads, execution and writes still validate their own snapshots.
@Service(Service.Level.PROJECT)
internal class ProjectChanges(project: Project) : Disposable {
    private val prefix = project.basePath?.trimEnd('/')?.plus("/")
    private val changes = MutableStateFlow(0L)
    val version = changes.asStateFlow()

    private fun affects(path: String): Boolean = prefix != null && path.startsWith(prefix) &&
        path.substring(prefix.length).splitToSequence('/').none(Privacy::ignoresDirectory)

    init {
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                if (file.isInLocalFileSystem && affects(file.path)) {
                    changes.update { it + 1 }
                    project.getServiceIfCreated(InlineState::class.java)?.invalidateVisible(event.document)
                }
            }
        }, this)
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun before(events: List<VFileEvent>) {
                if (events.any { affects(it.path) }) {
                    changes.update { it + 1 }
                    project.getServiceIfCreated(InlineState::class.java)?.invalidateVisible()
                }
            }

            override fun after(events: List<VFileEvent>) {
                if (events.any { affects(it.path) }) changes.update { it + 1 }
            }
        })
    }

    override fun dispose() {}
}
