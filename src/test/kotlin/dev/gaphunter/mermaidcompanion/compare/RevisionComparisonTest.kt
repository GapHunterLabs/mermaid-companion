package dev.gaphunter.mermaidcompanion.compare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.JLabel

/** What the dialog shows for each version that is picked, and in which order. */
class RevisionComparisonTest {
    private val main = Revision(Revision.Kind.BRANCH, "refs/heads/main", "main")
    private val old = Revision(Revision.Kind.TAG, "refs/tags/v1", "v1")
    private val last = Revision(Revision.Kind.LAST_COMMIT, "HEAD", "Last commit")

    private val pending = mutableListOf<() -> Unit>()
    private val shown = mutableListOf<ComparisonView>()
    private var now = "flowchart TD\n  A-->B\n  B-->C\n"

    private fun comparison(contents: Map<Revision, RevisionContent>) = RevisionComparison(
        "flow.mmd", contents::getValue, { now }, background = { pending += it }, ui = { it() }, show = { shown += it },
    )

    private fun runAll() { while (pending.isNotEmpty()) pending.removeAt(0)() }

    private fun only(content: RevisionContent, revision: Revision = main): ComparisonView {
        comparison(mapOf(revision to content)).select(revision)
        runAll()
        return shown.last()
    }

    @Test
    fun aVersionIsComparedWithTheDiagramAsItIsNow() {
        val view = only(RevisionContent.Text("flowchart TD\n  A-->B\n  A-->X\n")) as ComparisonView.Diagrams
        assertEquals("flow.mmd (main)", view.beforeTitle)
        assertEquals(setOf("C"), view.diff.added)
        assertEquals(setOf("X"), view.diff.removed)
        assertEquals(setOf("A", "B"), view.diff.changed)
        assertEquals("1 added, 1 removed, 2 changed", view.status)
        assertEquals(now, view.after)
    }

    @Test
    fun aDiagramThatIsNotInTheVersionIsAllNew() {
        val view = only(RevisionContent.Missing) as ComparisonView.OnlyAfter
        assertEquals(setOf("A", "B", "C"), view.diff.added)
        assertTrue(view.diff.removed.isEmpty() && view.diff.changed.isEmpty())
        assertEquals("3 added, 0 removed, 0 changed", view.status)
        assertEquals("flow.mmd isn't in main: everything in it is new.", view.message)
        assertEquals(now, view.after)
    }

    @Test
    fun aVersionThatCannotBeReadOutlinesNothing() {
        val messages = mapOf(
            RevisionContent.Failed to "Git couldn't read flow.mmd in main.",
            RevisionContent.NotAFile to "flow.mmd isn't a regular file in main.",
            RevisionContent.TooLarge to "flow.mmd is over 1 MB in main.",
        )
        for ((content, message) in messages) {
            val view = only(content) as ComparisonView.OnlyAfter
            assertEquals(message, view.message)
            assertTrue("nothing was compared, so no node can look new", view.diff.isEmpty)
            assertEquals("Nothing was compared", view.status)
            assertEquals(now, view.after)
        }
    }

    @Test
    fun anEmptyVersionIsNotAMissingOne() {
        val view = only(RevisionContent.Text("")) as ComparisonView.Diagrams
        assertEquals("", view.before)
        assertEquals(setOf("A", "B", "C"), view.diff.added)
    }

    @Test
    fun theSameDiagramHasNoChanges() {
        assertEquals("No node was added, removed or changed", only(RevisionContent.Text(now), last).status)
        assertEquals("flow.mmd (the last commit)", (shown.last() as ComparisonView.Diagrams).beforeTitle)
    }

    @Test
    fun onlyTheLastVersionPickedIsShown() {
        val c = comparison(mapOf(main to RevisionContent.Text("graph TD\n  M-->N\n"), old to RevisionContent.Text("graph TD\n  O-->P\n")))
        c.select(main)
        c.select(old)
        // The first answer comes last.
        pending.removeAt(1)()
        pending.removeAt(0)()
        val diagrams = shown.filterIsInstance<ComparisonView.Diagrams>()
        assertEquals(listOf("flow.mmd (v1)"), diagrams.map { it.beforeTitle })
        assertEquals("flow.mmd (v1)", (shown.last() as ComparisonView.Diagrams).beforeTitle)
    }

    @Test
    fun choosingTheSameVersionAgainReadsNothing() {
        val c = comparison(mapOf(main to RevisionContent.Missing, old to RevisionContent.Missing))
        c.select(main)
        c.select(main)
        assertEquals(1, pending.size)
        runAll()
        c.select(main)
        assertEquals(0, pending.size)
        c.select(old)
        c.select(main)
        assertEquals(2, pending.size)
    }

    @Test
    fun aVersionGitCouldNotReadCanBeChosenAgain() {
        val c = comparison(mapOf(main to RevisionContent.Failed))
        c.select(main)
        runAll()
        c.select(main)
        assertEquals(1, pending.size)
    }

    @Test
    fun theDiagramIsReadWhenTheVersionArrives() {
        comparison(mapOf(main to RevisionContent.Missing)).select(main)
        now = "flowchart TD\n  Z-->Y\n"
        runAll()
        val view = shown.last() as ComparisonView.OnlyAfter
        assertEquals(now, view.after)
        assertEquals(setOf("Y", "Z"), view.diff.added)
    }

    @Test
    fun whileReadingNothingButTheStatusChanges() {
        comparison(mapOf(main to RevisionContent.Missing)).select(main)
        assertEquals(listOf<ComparisonView>(ComparisonView.Reading("Reading main...")), shown)
    }

    @Test
    fun aNameThatLooksLikeHtmlIsShownAsText() {
        val hostile = "<html><img src='http://example.com/x.png'>.mmd (main)"
        assertNotNull("a plain JLabel does render it", JLabel(hostile).getClientProperty("html"))
        val label = plain(JLabel()).apply { text = hostile }
        assertNull(label.getClientProperty("html"))
        assertEquals(hostile, label.text)
    }

    // --- the statements a page receives ---

    @Test
    fun anotherVersionStartsFromAnEmptyPage() {
        val script = PaneScript()
        val first = script.draw("graph TD\n  A-->B", "{\"A\":\"changed\"}")
        assertEquals(PaneScript.CLEAR, first.first())
        assertEquals(3, first.size)
        assertTrue(first[1].startsWith("window.gapHunterSetMarks(") && "changed" in first[1])
        assertTrue(first[2].startsWith("window.gapHunterRender(") && "A-->B" in first[2])
        assertEquals(PaneScript.CLEAR, script.draw("graph TD\n  A-->C", "{}").first())
    }

    @Test
    fun theSameDiagramOnlyChangesItsOutlines() {
        val script = PaneScript()
        script.draw("graph TD\n  A-->B", "{}")
        val again = script.draw("graph TD\n  A-->B", "{\"B\":\"added\"}")
        assertEquals(1, again.size)
        assertTrue(again[0].startsWith("window.gapHunterSetMarks(") && "added" in again[0])
    }

    @Test
    fun aPageThatLoadsLateGetsTheLastStateAsked() {
        val script = PaneScript()
        assertEquals(emptyList<String>(), script.again())
        script.draw("graph TD\n  A-->B", "{}")
        script.draw("graph TD\n  A-->C", "{}")
        assertTrue("A-->C" in script.again().last())
        assertEquals(listOf(PaneScript.CLEAR), script.clear())
        assertEquals("a message is on screen", emptyList<String>(), script.again())
        assertEquals("drawn again after the message", 3, script.draw("graph TD\n  A-->C", "{}").size)
    }

    @Test
    fun aDiagramCannotEndItsStatement() {
        val hostile = "graph TD\n  A[`);alert(1);//]-->B[\${x}]\\"
        val render = PaneScript().draw(hostile, "{\"`\":\"added\"}")
        for (s in render.drop(1)) {
            val inside = s.substringAfter('`').substringBeforeLast('`')
            assertFalse(s, Regex("""(?<!\\)(\\\\)*`""").containsMatchIn(inside))
            assertFalse(s, Regex("""(?<!\\)(\\\\)*\$\{""").containsMatchIn(inside))
        }
    }
}
