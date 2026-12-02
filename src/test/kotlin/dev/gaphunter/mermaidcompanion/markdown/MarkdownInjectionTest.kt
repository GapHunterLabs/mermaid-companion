package dev.gaphunter.mermaidcompanion.markdown

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.gaphunter.mermaidcompanion.lang.MermaidLanguage

/** ```mermaid blocks in a real Markdown file: the block is Mermaid code, with validation and completion. */
class MarkdownInjectionTest : BasePlatformTestCase() {

    /** The languages injected into the file's code fences (findInjectedElementAt finds none in a light test). */
    private fun injectedLanguages() = PsiTreeUtil.findChildrenOfType(myFixture.file, PsiLanguageInjectionHost::class.java)
        .flatMap { InjectedLanguageManager.getInstance(project).getInjectedPsiFiles(it).orEmpty() }
        .map { it.first.containingFile.language }

    /** After completing inside a block the fixture's editor is the injected one; read the Markdown file itself. */
    private fun hostText(): String = ((myFixture.editor as? com.intellij.injected.editor.EditorWindow)?.delegate ?: myFixture.editor).document.text

    fun `test a mermaid block is Mermaid Companion code`() {
        myFixture.configureByText("README.md", "# Doc\n\n```mermaid\nflowchart TD\n  A --> B\n```\n\n~~~Mermaid\npie\n~~~\n")
        assertEquals(listOf(MermaidLanguage, MermaidLanguage), injectedLanguages())
    }

    fun `test other blocks are left alone`() {
        myFixture.configureByText("README.md", "```js\nconst a = 1\n```\n```mermaidx\npie\n```\n```\npie\n```\n")
        assertFalse(injectedLanguages().toString(), MermaidLanguage in injectedLanguages())
    }

    fun `test a syntax error inside the block is reported`() {
        myFixture.configureByText("README.md", "text\n\n```mermaid\nflowchart TD\n  A[unclosed --> B\n```\n")
        val errors = myFixture.doHighlighting(HighlightSeverity.ERROR).map { it.description }
        assertTrue(errors.toString(), errors.any { it?.contains("Unmatched") == true || it?.contains("unclosed", ignoreCase = true) == true })
    }

    fun `test a valid block has no error`() {
        myFixture.configureByText("README.md", "```mermaid\nsequenceDiagram\n  Alice->>Bob: hi (and bye)\n```\n")
        assertEquals(emptyList<Any>(), myFixture.doHighlighting(HighlightSeverity.ERROR).map { it.description })
    }

    fun `test completion inside the block`() {
        // One match: the IDE inserts it right away, at the end of the block's last line too.
        myFixture.configureByText("README.md", "```mermaid\nflowchart TD\n  start --> stop\n  sta<caret>\n```\n")
        myFixture.completeBasic()
        assertEquals("```mermaid\nflowchart TD\n  start --> stop\n  start\n```\n", hostText())
        // Several matches: a list.
        myFixture.configureByText("README.md", "```mermaid\nflowchart TD\n  start --> stop\n  st<caret>\n  x --> y\n```\n")
        val items = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
        assertTrue(items.toString(), "start" in items && "stop" in items && "style" in items)
    }
}
