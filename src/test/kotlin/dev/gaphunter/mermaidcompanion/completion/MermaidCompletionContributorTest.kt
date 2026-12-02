package dev.gaphunter.mermaidcompanion.completion

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** The contributor in a real editor: the lookup shows what the model suggests, and nothing in free text. */
class MermaidCompletionContributorTest : BasePlatformTestCase() {

    fun `test keywords and ids in a flowchart`() {
        myFixture.configureByText("d.mmd", "flowchart TD\n  start --> check\n  st<caret>\n")
        val items = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
        assertTrue(items.toString(), "start" in items && "style" in items)
        assertFalse(items.toString(), "participant" in items)
    }

    fun `test a single match is inserted`() {
        myFixture.configureByText("d.mmd", "flowchart TD\n  A@{ shape: lin-cy<caret> }\n")
        myFixture.completeBasic()
        assertEquals("flowchart TD\n  A@{ shape: lin-cyl }\n", myFixture.editor.document.text)
    }

    fun `test diagram types at the start`() {
        myFixture.configureByText("d.mmd", "seq<caret>")
        myFixture.completeBasic()
        assertEquals("sequenceDiagram", myFixture.editor.document.text)
    }

    fun `test nothing inside a label`() {
        myFixture.configureByText("d.mmd", "flowchart TD\n  start --> A[sta<caret>\n")
        val items = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
        assertTrue(items.toString(), items.isEmpty())
        assertEquals("flowchart TD\n  start --> A[sta\n", myFixture.editor.document.text)
    }
}
