package dev.gaphunter.mermaidcompanion.markdown

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.testFramework.LightVirtualFile
import dev.gaphunter.mermaidcompanion.lang.MermaidFileType

/**
 * Editor context menu in a Markdown file: opens the ```mermaid block at the caret in the Mermaid Companion
 * preview (zoom, pan, copy, export). The preview shows a copy of the block as it is now; edits stay in the
 * Markdown file, where the block keeps its colors and validation.
 */
class OpenMermaidBlockInPreviewAction : AnAction(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        e.presentation.isEnabledAndVisible = editor != null && file != null && isMarkdown(file.name) &&
            MarkdownMermaidBlocks.blockAt(editor.document.text, editor.caretModel.offset) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val block = MarkdownMermaidBlocks.blockAt(editor.document.text, editor.caretModel.offset) ?: return
        val preview = previewFile(file.name, block)
        val manager = FileEditorManager.getInstance(project)
        manager.openFile(preview, true)
        // Show the drawing, not the text: the point of the action is to see the diagram.
        manager.setSelectedEditor(preview, "mermaid-companion-preview")
        thisLogger().info("Mermaid Companion: opened the Markdown block at line ${block.line} in the preview")
    }

    companion object {
        fun isMarkdown(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in setOf("md", "markdown")

        /** A read-only copy of the block, named after the Markdown file and the block's line so tabs stay apart. */
        fun previewFile(markdownName: String, block: MarkdownMermaidBlocks.Block): LightVirtualFile =
            LightVirtualFile("${markdownName.substringBeforeLast('.')} (line ${block.line}).mmd", MermaidFileType, block.text).apply {
                isWritable = false
            }
    }
}
