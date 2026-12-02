package dev.gaphunter.mermaidcompanion.structure

import com.intellij.codeInsight.highlighting.HighlightUsagesHandler
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** Structure view, Highlight Usages and Rename in a real editor. */
class MermaidStructureTest : BasePlatformTestCase() {

    fun `test structure view lists the outline`() {
        myFixture.configureByText("d.mmd", "flowchart TD\n  a --> b\n  subgraph g\n    c\n  end\n")
        myFixture.testStructureView { view ->
            val tree = view.treeModel.root.children.map { it.presentation.presentableText }
            assertEquals(listOf("a", "b", "g"), tree)
        }
    }

    fun `test highlight usages marks ids and not labels`() {
        myFixture.configureByText("d.mmd", "flowchart TD\n  st<caret>art[start] --> b\n  b --> start\n")
        HighlightUsagesHandler.invoke(project, myFixture.editor, myFixture.file)
        val highlighted = myFixture.editor.markupModel.allHighlighters.map { myFixture.editor.document.getText(it.textRange) to it.startOffset }
        assertEquals(2, highlighted.count { it.first == "start" })
        assertFalse("the label isn't marked", highlighted.any { it.second == myFixture.editor.document.text.indexOf("[start]") + 1 })
    }

    fun `test rename changes every use in one undoable step`() {
        myFixture.configureByText("d.mmd", "flowchart TD\n  start[start] --> b\n  b --> start\n")
        MermaidRenameHandler.rename(project, myFixture.editor.document, "start", "begin")
        assertEquals("flowchart TD\n  begin[start] --> b\n  b --> begin\n", myFixture.editor.document.text)
        val textEditor = FileEditorManager.getInstance(project).getSelectedEditor(myFixture.file.virtualFile)
        UndoManager.getInstance(project).undo(textEditor)
        assertEquals("flowchart TD\n  start[start] --> b\n  b --> start\n", myFixture.editor.document.text)
    }

    fun `test rename refuses a name already used and changes nothing`() {
        myFixture.configureByText("d.mmd", "flowchart TD\n  a --> b\n")
        try {
            MermaidRenameHandler.rename(project, myFixture.editor.document, "a", "b")
            fail("expected a refusal")
        } catch (e: IllegalArgumentException) {
            assertEquals("flowchart TD\n  a --> b\n", myFixture.editor.document.text)
        }
    }

    fun `test rename is offered on an id only`() {
        myFixture.configureByText("d.mmd", "flowchart TD\n  a<caret> --> b[label]\n")
        val handler = MermaidRenameHandler()
        assertTrue(handler.isAvailableOnDataContext(dataContext()))
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("label") + 2)
        assertFalse(handler.isAvailableOnDataContext(dataContext()))
        myFixture.editor.caretModel.moveToOffset(3)
        assertFalse("not on the header", handler.isAvailableOnDataContext(dataContext()))
    }

    private fun dataContext() = com.intellij.openapi.actionSystem.impl.SimpleDataContext.builder()
        .add(com.intellij.openapi.actionSystem.CommonDataKeys.EDITOR, myFixture.editor)
        .add(com.intellij.openapi.actionSystem.CommonDataKeys.PSI_FILE, myFixture.file)
        .build()
}
