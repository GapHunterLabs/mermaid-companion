package dev.gaphunter.mermaidcompanion.keywords

import dev.gaphunter.mermaidcompanion.inspection.MermaidSyntaxChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The diagram types mermaid.js added after 11.16 (and the ones 11.16 already had but this plugin didn't know).
 * The headers are the exact spellings mermaid.js 12.4.1 detects, checked with mermaid.parse: a spelling it
 * doesn't detect (`venn` without `-beta`) must not be treated as a known type either.
 */
class NewDiagramTypesTest {

    private val headers = mapOf(
        "agentflow" to "agentflow", "agentflow-beta" to "agentflow", "cynefin-beta" to "cynefin",
        "eventmodeling" to "eventmodeling", "ishikawa" to "ishikawa", "ishikawa-beta" to "ishikawa",
        "railroad-beta" to "railroad", "railroad-ebnf-beta" to "railroad", "railroad-abnf-beta" to "railroad",
        "railroad-peg-beta" to "railroad", "swimlane-beta" to "swimlane", "treeView-beta" to "treeView",
        "usecase-beta" to "usecase", "venn-beta" to "venn", "wardley-beta" to "wardley",
    )

    /** Spellings mermaid.js 12.4.1 answers with "No diagram type detected". */
    private val notDetected = listOf(
        "cynefin", "railroad", "railroad-ebnf", "swimlane", "swimlanes", "treeView", "treeview", "usecase", "venn",
        "wardley", "bpmn", "grid", "eventmodeling-beta", "Venn-beta", "VENN-BETA",
    )

    @Test
    fun everyDetectedHeaderIsAKnownTypeAndColored() {
        for ((header, type) in headers) {
            val result = MermaidKeywordScanner.scan("$header\n")
            assertEquals(header, type, result.type)
            assertEquals(header, MermaidKeywordScanner.Kind.DIAGRAM_TYPE, result.marks[0])
        }
    }

    @Test
    fun aSpellingMermaidDoesNotDetectIsNotAType() {
        for (header in notDetected) {
            val result = MermaidKeywordScanner.scan("$header\n")
            assertNull(header, result.type)
            assertTrue(header, result.marks.isEmpty())
        }
    }

    @Test
    fun keywordsAreColoredOnlyInTheirOwnType() {
        val venn = MermaidKeywordScanner.scan("venn-beta\n  set A\n  union A,B\n")
        assertEquals(2, venn.marks.values.count { it == MermaidKeywordScanner.Kind.KEYWORD })
        // The same words in a flowchart are node names.
        val flow = MermaidKeywordScanner.scan("flowchart TD\n  set --> union\n")
        assertEquals(0, flow.marks.values.count { it == MermaidKeywordScanner.Kind.KEYWORD })
        // Inside a label a keyword is just a word.
        val label = MermaidKeywordScanner.scan("usecase-beta\n  actor A\n  A --> B[\"actor end\"]\n")
        assertEquals(1, label.marks.values.count { it == MermaidKeywordScanner.Kind.KEYWORD })
    }

    /**
     * Before 2026.5.0 an unknown header fell through to the flowchart rules, which reported brackets the newer
     * syntaxes use freely (`usecase-beta` relations). Every detected header is now left unchecked.
     */
    @Test
    fun theCheckerNeverAppliesFlowchartRulesToANewType() {
        for (header in headers.keys) {
            val text = "$header\n  A --> B >\n  C[unclosed\n  \"open string\n"
            assertEquals(header, emptyList<Any>(), MermaidSyntaxChecker.check(text))
        }
    }

    @Test
    fun anUndetectedSpellingStillGetsTheFlowchartRules() {
        // Unchanged behavior for text mermaid itself rejects: the bracket is still reported.
        assertFalse(MermaidSyntaxChecker.check("venn\n  C[unclosed\n").isEmpty())
    }

    @Test
    fun headersWorkAfterFrontMatterDirectivesAndComments() {
        val text = "---\ntitle: T\n---\n%%{init: {\"theme\": \"dark\"}}%%\n%% note\nwardley-beta\n  component A\n"
        assertEquals("wardley", MermaidKeywordScanner.scan(text).type)
        assertEquals(emptyList<Any>(), MermaidSyntaxChecker.check(text + "  B[\n"))
    }
}
