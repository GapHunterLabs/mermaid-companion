package dev.gaphunter.mermaidcompanion.templates

import com.intellij.icons.AllIcons
import com.intellij.ide.actions.CreateFileFromTemplateAction
import com.intellij.ide.actions.CreateFileFromTemplateDialog
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager

/** File > New > Mermaid Diagram: a new `.mmd` file that starts from the chosen type's template. */
class NewMermaidDiagramAction : CreateFileFromTemplateAction(), DumbAware {

    override fun buildDialog(project: Project, directory: PsiDirectory, builder: CreateFileFromTemplateDialog.Builder) {
        builder.setTitle("New Mermaid Diagram")
        for (template in DiagramTemplates.ALL) builder.addKind(template.displayName, AllIcons.FileTypes.Text, template.id)
        builder.setValidator(object : InputValidatorEx {
            override fun getErrorText(inputString: String): String? = DiagramFileNames.problem(inputString) { directory.findFile(it) != null }
            override fun checkInput(inputString: String): Boolean = getErrorText(inputString) == null
            override fun canClose(inputString: String): Boolean = checkInput(inputString)
        })
    }

    override fun getActionName(directory: PsiDirectory?, newName: String, templateName: String?): String =
        "Create Mermaid Diagram $newName"

    override fun createFile(name: String, templateName: String, dir: PsiDirectory): PsiFile? = create(dir, name, templateName)

    companion object {
        /**
         * Creates `name` (with `.mmd` added unless it already ends in `.mmd` or `.mermaid`) in [dir] with the
         * template's text. Fails fast, naming what's wrong, for a bad name, an existing file or an unknown template.
         */
        fun create(dir: PsiDirectory, name: String, templateId: String): PsiFile {
            DiagramFileNames.problem(name) { dir.findFile(it) != null }?.let { throw IllegalArgumentException(it) }
            val text = DiagramTemplates.content(templateId) ?: throw IllegalArgumentException("Unknown diagram template: $templateId")
            val fileName = DiagramFileNames.withExtension(name)
            return WriteCommandAction.writeCommandAction(dir.project).withName("Create Mermaid Diagram").compute<PsiFile, RuntimeException> {
                val file = dir.virtualFile.createChildData(this, fileName)
                VfsUtil.saveText(file, text)
                PsiManager.getInstance(dir.project).findFile(file) ?: error("Created $fileName but it can't be opened")
            }
        }
    }
}

/** Names for new diagram files: rules shared by the dialog's validator and [NewMermaidDiagramAction.create]. */
object DiagramFileNames {
    private val INVALID = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    fun withExtension(name: String): String {
        val trimmed = name.trim()
        val lower = trimmed.lowercase()
        return if (lower.endsWith(".mmd") || lower.endsWith(".mermaid")) trimmed else "$trimmed.mmd"
    }

    /** Why [name] can't be used, or null when it can. [exists] tells whether a file of that name is already there. */
    fun problem(name: String, exists: (String) -> Boolean): String? {
        val trimmed = name.trim()
        val base = trimmed.removeSuffix(".mmd").removeSuffix(".mermaid")
        return when {
            trimmed.isEmpty() || base.isEmpty() -> "Enter a file name"
            trimmed.any { it in INVALID || it.isISOControl() } -> "A file name can't contain / \\ : * ? \" < > | or control characters"
            trimmed == "." || trimmed == ".." || trimmed.endsWith(".") -> "Not a valid file name"
            trimmed.length > 200 -> "The name is too long"
            exists(withExtension(trimmed)) -> "${withExtension(trimmed)} already exists"
            else -> null
        }
    }
}
