package dev.gaphunter.mermaidcompanion.compare

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagramDiffTest {

    @Test
    fun addedRemovedAndChangedNodes() {
        val before = "flowchart TD\n  a[Start] --> b\n  b --> c\n  c --> d\n"
        val after = "flowchart TD\n  a[Begin] --> b\n  b --> c\n  c --> e\n"
        val r = DiagramDiff.compare(before, after)
        assertEquals(setOf("e"), r.added)
        assertEquals(setOf("d"), r.removed)
        // a's label changed; c's edge changed; b is the same.
        assertEquals(setOf("a", "c"), r.changed)
        assertEquals("1 added, 1 removed, 2 changed", DiagramDiff.summary(r))
    }

    @Test
    fun reorderingAndWhitespaceAreNotChanges() {
        val before = "flowchart TD\n  a --> b\n  b --> c\n"
        val after = "flowchart TD\n\n  b  -->   c\n  a --> b\n"
        val r = DiagramDiff.compare(before, after)
        assertTrue(r.isEmpty)
        assertEquals("No node was added, removed or changed", DiagramDiff.summary(r))
    }

    @Test
    fun labelsAndFreeTextAreNeverNodes() {
        // A message's text is not a node: the participants are unchanged.
        val r = DiagramDiff.compare("sequenceDiagram\n  Alice->>Bob: hello\n", "sequenceDiagram\n  Alice->>Bob: hello Carol\n")
        assertTrue(r.toString(), r.isEmpty)
        // Another arrow between them is a change of both.
        assertEquals(setOf("Alice", "Bob"), DiagramDiff.compare("sequenceDiagram\n  Alice->>Bob: hi\n", "sequenceDiagram\n  Alice-->>Bob: hi\n").changed)
        val f = DiagramDiff.compare("flowchart TD\n  a[x]\n", "flowchart TD\n  a[x y z]\n")
        assertEquals(emptySet<String>(), f.added)
        assertEquals(setOf("a"), f.changed)
    }

    @Test
    fun emptyAndIdenticalVersions() {
        assertTrue(DiagramDiff.compare("", "").isEmpty)
        val text = "flowchart TD\n  a --> b\n"
        assertTrue(DiagramDiff.compare(text, text).isEmpty)
        assertEquals(setOf("a", "b"), DiagramDiff.compare("", text).added)
        assertEquals(setOf("a", "b"), DiagramDiff.compare(text, "").removed)
    }

    @Test
    fun marksAreJsonTheCompanionPageAccepts() {
        val r = DiagramDiff.compare("flowchart TD\n  a --> b\n", "flowchart TD\n  a --> c\n")
        val before = JsonParser.parseString(DiagramDiff.beforeMarks(r)).asJsonObject
        val after = JsonParser.parseString(DiagramDiff.afterMarks(r)).asJsonObject
        assertEquals("removed", before["b"].asString)
        assertEquals("changed", before["a"].asString)
        assertEquals("added", after["c"].asString)
        assertEquals("changed", after["a"].asString)
        assertTrue(!after.has("b") && !before.has("c"))
    }

    @Test
    fun styleAndClassLinesCountForTheNodeTheyName() {
        val r = DiagramDiff.compare("flowchart TD\n  a --> b\n  style a fill:#fff\n", "flowchart TD\n  a --> b\n  style a fill:#000\n")
        assertEquals(setOf("a"), r.changed)
    }

    @Test
    fun aShapeChangeIsAChangeOfThatNodeOnly() {
        val r = DiagramDiff.compare("flowchart TD\n  a[x] --> b(y)\n", "flowchart TD\n  a{x} --> b(y)\n")
        assertEquals(setOf("a"), r.changed)
        val q = DiagramDiff.compare("flowchart TD\n  a[\"x --> y\"] --> b\n", "flowchart TD\n  a[\"x --> z\"] --> b\n")
        assertEquals(setOf("a"), q.changed)
        // An arrow written inside a label is not the edge: changing the real arrow changes both ends.
        val e = DiagramDiff.compare("flowchart TD\n  a[\"x -.- y\"] --> b\n", "flowchart TD\n  a[\"x -.- y\"] ==> b\n")
        assertEquals(setOf("a", "b"), e.changed)
    }

    /** The demo pair the walkthrough compares on camera: what the dialog has to report and outline. */
    @Test
    fun theDemoDraftComparesAsExpected() {
        val before = java.io.File("demo/order-flow.mmd").readText()
        val after = java.io.File("demo/order-flow.v2.mmd").readText()
        val r = DiagramDiff.compare(before, after)
        assertEquals(setOf("M", "P"), r.added)
        assertEquals(emptySet<String>(), r.removed)
        assertEquals(setOf("C", "I", "J", "L"), r.changed)
        assertEquals("2 added, 0 removed, 4 changed", DiagramDiff.summary(r))
    }

    @Test
    fun namesThatNeedEscapingStayValidJson() {
        val r = DiagramDiff.compare("flowchart TD\n  a\n", "flowchart TD\n  nodo_ñ\n  データ\n")
        val after = JsonParser.parseString(DiagramDiff.afterMarks(r)).asJsonObject
        assertEquals(setOf("nodo_ñ", "データ"), after.keySet())
    }
}
