package dev.gaphunter.mermaidcompanion.completion

import dev.gaphunter.mermaidcompanion.completion.MermaidCompletionModel.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Completion contexts: `|` in each text marks the caret. */
class MermaidCompletionModelTest {

    private fun at(textWithCaret: String): MermaidCompletionModel.Result {
        val offset = textWithCaret.indexOf('|')
        require(offset >= 0 && textWithCaret.indexOf('|', offset + 1) < 0) { "one caret" }
        return MermaidCompletionModel.suggest(textWithCaret.removeRange(offset, offset + 1), offset)
    }

    private fun texts(r: MermaidCompletionModel.Result) = r.items.map { it.text }

    @Test
    fun diagramTypeBeforeTheFirstWord() {
        for (t in listOf("|", "fl|", "  |", "\n\n|", "%% comment\n|", "|\nflowchart TD", "---\ntitle: x\n---\n|", "%%{init: {}}%%\n|")) {
            val r = at(t)
            assertEquals(t, Context.DIAGRAM_TYPE, r.context)
            assertTrue(t, "flowchart" in texts(r) && "venn-beta" in texts(r) && "sequenceDiagram" in texts(r))
        }
        // Only spellings mermaid detects.
        assertFalse("venn" in texts(at("|")))
    }

    @Test
    fun keywordsOfTheTypeAndIdsInTheBody() {
        val r = at("flowchart TD\n  start --> check\n  check --> done\n  |")
        assertEquals(Context.BODY, r.context)
        assertTrue(texts(r).containsAll(listOf("subgraph", "end", "classDef", "start", "check", "done")))
        assertFalse("sequence keywords stay out", "participant" in texts(r))
        assertFalse("the header is not an id", "flowchart" in texts(r))

        val s = at("sequenceDiagram\n  participant Alice\n  Alice->>Bob: hi\n  |")
        assertTrue(texts(s).containsAll(listOf("participant", "loop", "Alice", "Bob")))
        assertFalse("message text is not an id", "hi" in texts(s))
    }

    @Test
    fun idsAfterTheCaretCountAndTheWordBeingTypedDoesNot() {
        val r = at("flowchart TD\n  sta|\n  start --> stop\n")
        assertTrue(texts(r).containsAll(listOf("start", "stop")))
        assertFalse("sta" in texts(r))
    }

    @Test
    fun nothingInsideLabelsStringsOrFreeText() {
        for (t in listOf(
            "flowchart TD\n  A[Some |",
            "flowchart TD\n  A(\"quoted | text\")",
            "flowchart TD\n  A[\"open |",
            "sequenceDiagram\n  Alice->>Bob: hello |",
            "gantt\n  Design : done, |",
            "flowchart TD\n  A{decide |}",
        )) {
            val r = at(t)
            assertEquals(t, Context.FREE_TEXT, r.context)
            assertTrue(t, r.items.isEmpty())
        }
        // A closed label earlier on the line doesn't make the rest free text.
        assertEquals(Context.BODY, at("flowchart TD\n  A[Start] --> |").context)
        // The next line is not free text.
        assertEquals(Context.BODY, at("sequenceDiagram\n  Alice->>Bob: hello\n  |").context)
    }

    @Test
    fun shapesAfterShapeKey() {
        for (t in listOf("flowchart TD\n  A@{ shape: |", "flowchart TD\n  A@{shape:cy|", "flowchart TD\n  A@{ label: \"x\", shape: |")) {
            val r = at(t)
            assertEquals(t, Context.SHAPE, r.context)
            assertTrue(texts(r).containsAll(listOf("rect", "cyl", "diam", "lin-cyl", "person", "browser")))
        }
        assertEquals(53, MermaidCompletionModel.SHAPES.size)
        // After the brace closed, it's the body again.
        assertEquals(Context.BODY, at("flowchart TD\n  A@{ shape: cyl } --> |").context)
    }

    @Test
    fun configKeysAndValues() {
        val keys = at("---\n|\n---\nflowchart TD\n")
        assertEquals(Context.CONFIG_KEY, keys.context)
        assertTrue(texts(keys).containsAll(listOf("title", "config", "theme", "look", "layout")))
        // Front matter still being typed (no closing ---).
        assertEquals(Context.CONFIG_KEY, at("---\nti|").context)

        assertEquals(listOf("classic", "handDrawn", "neo"), texts(at("---\nconfig:\n  look: |\n---\nflowchart TD")))
        assertEquals(listOf("dagre", "elk", "layered"), texts(at("---\nconfig:\n  layout: el|\n---\nflowchart TD")))
        assertTrue("dark" in texts(at("%%{init: {\"theme\": \"|\"}}%%\nflowchart TD")))
        assertTrue("forest" in texts(at("%%{init: {'theme':|}}%%\nflowchart TD")))
        // A key ending in "theme" is not the theme key.
        assertEquals(Context.CONFIG_KEY, at("---\nconfig:\n  mytheme: |\n---\nflowchart TD").context)
        // An unclosed directive runs to the end of the file.
        assertEquals(Context.CONFIG_KEY, at("%%{init: {|").context)
        // Right after a closed directive it's the diagram again.
        assertEquals(Context.DIAGRAM_TYPE, at("%%{init: {}}%%|").context)
        // The plugin's own presets are toolbar settings, not something mermaid understands in the file.
        assertFalse("blueprint" in texts(at("---\nconfig:\n  theme: |\n---\n")))
    }

    @Test
    fun edgeOffsetsNeverThrow() {
        val text = "flowchart TD\n  A --> B\n"
        for (offset in listOf(-5, 0, 1, text.length, text.length + 10)) MermaidCompletionModel.suggest(text, offset)
        MermaidCompletionModel.suggest("", 0)
        MermaidCompletionModel.suggest("﻿", 1)
        MermaidCompletionModel.suggest("---", 3)
        MermaidCompletionModel.suggest("%%{", 3)
        MermaidCompletionModel.suggest("flowchart TD\n  A[\"", 18)
    }

    @Test
    fun idsAreBoundedOnHugeDiagrams() {
        val big = buildString {
            append("flowchart TD\n")
            for (i in 0 until 3000) append("  n$i --> m$i\n")
        }
        val r = MermaidCompletionModel.suggest(big + "  ", big.length + 2)
        assertTrue(r.items.count { it.typeText == "id" } <= 500)
    }
}
