package dev.gaphunter.mermaidcompanion.structure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MermaidIdsTest {

    private fun names(nodes: List<MermaidIds.Node>): List<String> = nodes.map { n ->
        if (n.children.isEmpty()) n.name else n.name + names(n.children).joinToString(",", "(", ")")
    }

    @Test
    fun renameTouchesIdsOnlyNeverLabelsOrFreeText() {
        val text = """
            flowchart TD
              start[start here] --> check{start?}
              check -->|start| done
              check -- start --> start
              click start "https://example.com/start"
              style start fill:#f9f
              %% start in a comment
        """.trimIndent()
        val renamed = MermaidIds.rename(text, "start", "begin")
        assertEquals(
            """
            flowchart TD
              begin[start here] --> check{start?}
              check -->|start| done
              check -- start --> begin
              click begin "https://example.com/start"
              style begin fill:#f9f
              %% start in a comment
            """.trimIndent(),
            renamed,
        )
    }

    @Test
    fun sequenceMessagesAndAliasesStayAsWritten() {
        val text = "sequenceDiagram\n  participant Alice as Alice the admin\n  Alice->>Bob: Alice says hi\n  Note over Alice: Alice\n"
        assertEquals(
            "sequenceDiagram\n  participant Ann as Alice the admin\n  Ann->>Bob: Alice says hi\n  Note over Ann: Alice\n",
            MermaidIds.rename(text, "Alice", "Ann"),
        )
    }

    @Test
    fun directivesFrontMatterAndOtherWordsAreUntouched() {
        val text = "---\ntitle: node\n---\n%%{init: {\"node\": 1}}%%\nflowchart TD\n  node --> nodeB\n  nodeB --> node-2\n"
        assertEquals(
            "---\ntitle: node\n---\n%%{init: {\"node\": 1}}%%\nflowchart TD\n  n1 --> nodeB\n  nodeB --> node-2\n",
            MermaidIds.rename(text, "node", "n1"),
        )
    }

    @Test
    fun renameRefusesBadNames() {
        val text = "flowchart TD\n  a --> b\n"
        assertNull(MermaidIds.renameProblem(text, "a", "c"))
        assertNull(MermaidIds.renameProblem(text, "a", "c-1"))
        assertNull(MermaidIds.renameProblem(text, "a", "nodo_ñ"))
        for (bad in listOf("", " ", "a b", "-c", "c-", "c--d", "c[x]", "c\"", "c;d", "c:d", "c|d", "c\nd", "x".repeat(201))) {
            assertNotNull("'$bad' accepted", MermaidIds.renameProblem(text, "a", bad))
        }
        assertNull(MermaidIds.renameProblem(text, "a", "x".repeat(200)))
        assertEquals("The name is unchanged", MermaidIds.renameProblem(text, "a", "a"))
        assertNotNull("keyword", MermaidIds.renameProblem(text, "a", "subgraph"))
        assertNotNull("diagram type", MermaidIds.renameProblem(text, "a", "flowchart"))
        assertNotNull("would merge two nodes", MermaidIds.renameProblem(text, "a", "b"))
        try {
            MermaidIds.rename(text, "a", "b")
            throw AssertionError("expected a refusal")
        } catch (e: IllegalArgumentException) {
            // nothing renamed
        }
    }

    @Test
    fun idAtAndOccurrences() {
        val text = "flowchart TD\n  abc --> d\n  d --> abc\n"
        val first = text.indexOf("abc")
        assertEquals(first to "abc", MermaidIds.idAt(text, first))
        assertEquals(first to "abc", MermaidIds.idAt(text, first + 3))
        assertNull(MermaidIds.idAt(text, 0)) // the header
        assertNull(MermaidIds.idAt(text, text.indexOf("-->") + 1))
        assertEquals(listOf(first, text.lastIndexOf("abc")), MermaidIds.occurrences(text, "abc"))
        assertEquals(emptyList<Int>(), MermaidIds.occurrences(text, "ab"))
        assertNull(MermaidIds.idAt("", 0))
    }

    @Test
    fun outlineNestsSubgraphsAndListsEachIdOnce() {
        val text = """
            flowchart TD
              a --> b
              subgraph one [First]
                c --> d
                subgraph two
                  e
                end
              end
              d --> a
              subgraph "no id"
                f
              end
        """.trimIndent()
        assertEquals(listOf("a", "b", "one(c,d,two(e))", "subgraph(f)"), names(MermaidIds.outline(text)))
        assertEquals(text.indexOf("a -->"), MermaidIds.outline(text)[0].offset)
    }

    @Test
    fun stylingWordsAndTheHeaderLineAreNotIds() {
        val text = "flowchart LR\n  a --> b\n  style a fill:#f9f,stroke:#333\n  classDef hot fill:red\n  linkStyle 0 stroke:blue\n  class a,b hot\n"
        assertEquals(listOf("a", "b"), names(MermaidIds.outline(text)))
        // `class a,b hot`: a and b are ids, hot is the class.
        assertEquals(3, MermaidIds.occurrences(text, "a").size)
        assertEquals(emptyList<Int>(), MermaidIds.occurrences(text, "hot"))
        assertEquals(emptyList<Int>(), MermaidIds.occurrences(text, "LR"))
        assertEquals(emptyList<Int>(), MermaidIds.occurrences(text, "fill"))
        assertEquals(
            "flowchart LR\n  x --> b\n  style x fill:#f9f,stroke:#333\n  classDef hot fill:red\n  linkStyle 0 stroke:blue\n  class x,b hot\n",
            MermaidIds.rename(text, "a", "x"),
        )
        // In a class diagram `class Name` declares an id.
        assertEquals(listOf("Animal", "Dog"), names(MermaidIds.outline("classDiagram\n  class Animal\n  Animal <|-- Dog\n")))
        // A node may share its name with a direction word on another line.
        assertEquals(listOf("TD"), names(MermaidIds.outline("flowchart TD\n  TD\n")))
    }

    @Test
    fun outlineOfOtherTypesIsFlat() {
        assertEquals(listOf("Alice", "Bob"), names(MermaidIds.outline("sequenceDiagram\n  Alice->>Bob: hi\n  Bob-->>Alice: ok\n")))
        // An unclosed subgraph still shows, and a stray end closes nothing.
        assertEquals(listOf("s(x)"), names(MermaidIds.outline("flowchart TD\n  subgraph s\n    x\n")))
        assertEquals(listOf("x"), names(MermaidIds.outline("flowchart TD\n  end\n  x\n")))
        assertEquals(emptyList<String>(), names(MermaidIds.outline("")))
    }
}
