package dev.gaphunter.mermaidcompanion.structure

import com.intellij.codeInsight.highlighting.HighlightUsagesHandlerBase
import com.intellij.codeInsight.highlighting.HighlightUsagesHandlerFactoryBase
import com.intellij.icons.AllIcons
import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewModelBase
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.rename.RenameHandler
import com.intellij.util.Consumer
import dev.gaphunter.mermaidcompanion.lang.MermaidLanguage
import javax.swing.Icon

/** Structure tool window for Mermaid files: the outline of [MermaidIds.outline], each entry navigating to its first use. */
class MermaidStructureViewFactory : PsiStructureViewFactory {
    override fun getStructureViewBuilder(psiFile: PsiFile): StructureViewBuilder = object : TreeBasedStructureViewBuilder() {
        override fun createStructureViewModel(editor: Editor?): StructureViewModel =
            object : StructureViewModelBase(psiFile, editor, FileElement(psiFile)) {}

        override fun isRootNodeShown(): Boolean = false
    }

    private class FileElement(private val file: PsiFile) : StructureViewTreeElement {
        override fun getValue(): Any = file
        override fun getPresentation(): ItemPresentation = Presentation(file.name, null)
        override fun getChildren(): Array<TreeElement> =
            MermaidIds.outline(file.text).map { NodeElement(file, it) }.toTypedArray()
        override fun navigate(requestFocus: Boolean) = file.navigate(requestFocus)
        override fun canNavigate(): Boolean = file.canNavigate()
        override fun canNavigateToSource(): Boolean = file.canNavigateToSource()
    }

    private class NodeElement(private val file: PsiFile, private val node: MermaidIds.Node) : StructureViewTreeElement {
        override fun getValue(): Any = node
        override fun getPresentation(): ItemPresentation = Presentation(
            node.name,
            if (node.kind == MermaidIds.Kind.SUBGRAPH) AllIcons.Nodes.Folder else AllIcons.Nodes.Tag,
        )
        override fun getChildren(): Array<TreeElement> = node.children.map { NodeElement(file, it) }.toTypedArray()
        override fun navigate(requestFocus: Boolean) {
            val vf = file.virtualFile ?: return
            OpenFileDescriptor(file.project, vf, node.offset).navigate(requestFocus)
        }
        override fun canNavigate(): Boolean = file.virtualFile != null
        override fun canNavigateToSource(): Boolean = canNavigate()
    }

    private class Presentation(private val text: String, private val icon: Icon?) : ItemPresentation {
        override fun getPresentableText(): String = text
        override fun getIcon(unused: Boolean): Icon? = icon
    }
}

/** Highlight Usages (Ctrl+Shift+F7) on an id: every use of it in the diagram, never the same word in a label. */
class MermaidHighlightUsagesFactory : HighlightUsagesHandlerFactoryBase() {
    override fun createHighlightUsagesHandler(editor: Editor, file: PsiFile, target: PsiElement): HighlightUsagesHandlerBase<*>? {
        if (file.language != MermaidLanguage) return null
        val (_, word) = MermaidIds.idAt(file.text, editor.caretModel.offset) ?: return null
        return object : HighlightUsagesHandlerBase<PsiElement>(editor, file) {
            override fun getTargets(): List<PsiElement> = listOf(target)
            override fun selectTargets(targets: List<PsiElement>, selectionConsumer: Consumer<in List<PsiElement>>) = selectionConsumer.consume(targets)
            override fun computeUsages(targets: List<PsiElement>) {
                for (start in MermaidIds.occurrences(file.text, word)) myReadUsages += TextRange(start, start + word.length)
            }
        }
    }
}

/**
 * Rename (Shift+F6) on an id in a Mermaid file or a Markdown ```mermaid block: renames every use of it in that
 * diagram, never the same word inside a label or free text, in one undoable step.
 */
class MermaidRenameHandler : RenameHandler {

    override fun isAvailableOnDataContext(dataContext: DataContext): Boolean {
        val editor = CommonDataKeys.EDITOR.getData(dataContext) ?: return false
        val file = CommonDataKeys.PSI_FILE.getData(dataContext) ?: return false
        return file.language == MermaidLanguage && MermaidIds.idAt(editor.document.text, editor.caretModel.offset) != null
    }

    override fun invoke(project: Project, editor: Editor, file: PsiFile, dataContext: DataContext) {
        val text = editor.document.text
        val (_, old) = MermaidIds.idAt(text, editor.caretModel.offset) ?: return
        val uses = MermaidIds.occurrences(text, old).size
        val newName = Messages.showInputDialog(
            project, "Rename '$old' ($uses ${if (uses == 1) "use" else "uses"} in this diagram) to:", "Rename Mermaid Id",
            null, old,
            object : InputValidatorEx {
                override fun getErrorText(inputString: String): String? = MermaidIds.renameProblem(text, old, inputString.trim())
                override fun checkInput(inputString: String): Boolean = getErrorText(inputString) == null
                override fun canClose(inputString: String): Boolean = checkInput(inputString)
            },
        )?.trim() ?: return
        rename(project, editor.document, old, newName)
    }

    override fun invoke(project: Project, elements: Array<out PsiElement>, dataContext: DataContext) = Unit

    companion object {
        /** Renames in [document] as one undoable command; fails fast (nothing changed) when the new name isn't allowed. */
        fun rename(project: Project, document: Document, old: String, newName: String) {
            val text = document.text
            MermaidIds.renameProblem(text, old, newName)?.let { throw IllegalArgumentException(it) }
            val offsets = MermaidIds.occurrences(text, old)
            WriteCommandAction.runWriteCommandAction(project, "Rename Mermaid Id", null, {
                for (start in offsets.asReversed()) document.replaceString(start, start + old.length, newName)
            })
        }
    }
}
