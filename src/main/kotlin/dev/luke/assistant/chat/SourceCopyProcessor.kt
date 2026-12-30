package dev.luke.assistant

import com.intellij.codeInsight.editorActions.CopyPastePostProcessor
import com.intellij.codeInsight.editorActions.TextBlockTransferableData
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import java.awt.datatransfer.DataFlavor
import java.lang.ref.WeakReference

// Local clipboard metadata holds neither a path nor a copy of the source text.
internal class SourceOrigin(editor: Editor, val start: Int, val end: Int) : TextBlockTransferableData {
    val project = WeakReference(editor.project)
    val document = WeakReference(editor.document)
    val stamp = editor.document.modificationStamp
    override fun getFlavor() = FLAVOR

    companion object {
        val FLAVOR = DataFlavor(DataFlavor.javaJVMLocalObjectMimeType + ";class=" + SourceOrigin::class.java.name,
            "CodeTwill selection", SourceOrigin::class.java.classLoader)
    }
}

internal class SourceCopyProcessor : CopyPastePostProcessor<SourceOrigin>(), DumbAware {
    override fun requiresAllDocumentsToBeCommitted(editor: Editor, project: Project) = false

    override fun collectTransferableData(file: PsiFile, editor: Editor, startOffsets: IntArray,
                                         endOffsets: IntArray): List<SourceOrigin> {
        if (startOffsets.size != 1 || endOffsets.size != 1 || startOffsets[0] >= endOffsets[0] ||
            file.virtualFile?.isInLocalFileSystem != true || editor.project == null) return emptyList()
        return listOf(SourceOrigin(editor, startOffsets[0], endOffsets[0]))
    }
}
