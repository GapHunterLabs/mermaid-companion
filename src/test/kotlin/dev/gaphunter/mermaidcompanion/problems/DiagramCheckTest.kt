package dev.gaphunter.mermaidcompanion.problems

import dev.gaphunter.mermaidcompanion.export.BatchExport
import dev.gaphunter.mermaidcompanion.export.ExportResult
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Path
import java.util.concurrent.CompletableFuture

class DiagramCheckTest {
    private val dir = Path.of("docs").toAbsolutePath()
    private val drawn = ArrayList<String>()
    private var created = 0
    private var closed = 0

    /** "bad" fails on its line 2, "slow" never ends, "throws" breaks the page's call; the rest draws. */
    private inner class Fake(val ready: Boolean = true) : DiagramCheck.Drawer {
        init { created++ }
        override fun awaitReady() = ready
        override fun close() { closed++ }
        override fun export(text: String, format: ExportFormat): CompletableFuture<ExportResult> {
            drawn += text
            return when {
                "slow" in text -> CompletableFuture()
                "throws" in text -> CompletableFuture.failedFuture(IllegalStateException("the page is gone"))
                "bad" in text -> CompletableFuture.completedFuture(ExportResult.Failed("Parse error on line 2: nope"))
                else -> CompletableFuture.completedFuture(ExportResult.Svg("<svg/>", text))
            }
        }
    }

    private fun source(name: String, text: String) = BatchExport.Source(dir, name, text)
    private fun mmd(vararg texts: String) = texts.mapIndexed { i, t -> DiagramCheck.Diagram(dir.resolve("$i.mmd"), 1, t) }
    private fun DiagramCheck.Report.lines() = problems.map { "${it.file.fileName}:${it.line} ${it.message}" }

    @Test
    fun everyDiagramOfEveryFileIsFoundWithItsLine() {
        val found = DiagramCheck.diagrams(
            listOf(
                source("flow.mmd", "pie\n"), source("flow.mermaid", "pie\n"), source("notes.txt", "pie\n"),
                source("README.md", "# A\n\n```mermaid\none\n```\n\n```kotlin\nno\n```\n~~~mermaid\r\ntwo\r\n~~~\n"), source("empty.md", ""),
            ),
        )
        assertEquals(listOf("flow.mmd:1", "flow.mermaid:1", "README.md:4", "README.md:11"), found.map { "${it.file.fileName}:${it.firstLine}" })
    }

    @Test
    fun theLineIsTheOneOfTheFile() {
        val report = DiagramCheck.run(DiagramCheck.diagrams(listOf(source("a.md", "# A\n```mermaid\npie\nbad\n```\n"), source("b.mmd", "pie\nbad\n")))) { Fake() }
        assertEquals(listOf("a.md:4 Parse error on line 2: nope", "b.mmd:2 Parse error on line 2: nope"), report.lines())
        assertEquals(2, report.checked)
        assertEquals(0, report.left)
        assertEquals(1, created)
        assertEquals(1, closed)
    }

    @Test
    fun anEmptyDiagramIsListedWithoutDrawingIt() {
        assertEquals(listOf("0.mmd:1 The diagram is empty.", "1.mmd:1 The diagram is empty."), DiagramCheck.run(mmd("", " \n\t\n")) { Fake() }.lines())
        assertEquals(0, created)
    }

    @Test
    fun aDiagramThatNeverEndsDoesNotTakeTheNextOnesWithIt() {
        val report = DiagramCheck.run(mmd("slow", "pie", "throws", "pie\nbad"), timeoutSeconds = 0) { Fake() }
        assertEquals(listOf("0.mmd:1 It didn't draw within 0 s.", "2.mmd:1 the page is gone", "3.mmd:2 Parse error on line 2: nope"), report.lines())
        assertEquals(2, created)
        assertEquals(2, closed)
    }

    @Test
    fun itStopsAfterThreeThatNeverEnd() {
        val report = DiagramCheck.run(mmd("slow", "slow", "pie", "slow", "pie", "bad"), timeoutSeconds = 0) { Fake() }
        assertEquals(4, report.checked)
        assertEquals(2, report.left)
        assertEquals("4 diagrams checked, 3 can't be drawn. 2 not checked (3 diagrams never ended).", DiagramCheck.summary(report))
    }

    @Test
    fun aPageThatDoesNotStartIsNotAProblemOfTheDiagrams() {
        for (drawer in listOf({ Fake(ready = false) }, { null })) {
            val report = DiagramCheck.run(mmd("pie", "bad"), newDrawer = drawer)
            assertEquals(DiagramCheck.Report(0, emptyList(), 2, DiagramCheck.NOT_STARTED), report)
        }
        assertEquals(created, closed)
    }

    @Test
    fun cancelingKeepsWhatWasFoundAndAddsNothing() {
        var canceled = false
        val report = DiagramCheck.run(mmd("bad", "pie", "slow", "bad"), isCanceled = { canceled }, progress = { if (it == 2) canceled = true }) { Fake() }
        assertEquals(DiagramCheck.Report(2, report.problems, 2, DiagramCheck.CANCELED), report)
        assertEquals(1, report.problems.size)
        assertEquals(1, closed)
    }

    @Test
    fun theLimitIsSaid() {
        fun run(n: Int) = DiagramCheck.run(List(n) { DiagramCheck.Diagram(dir.resolve("a.mmd"), 1, "pie") }) { Fake() }
        assertEquals("2000 diagrams checked, no problems found.", DiagramCheck.summary(run(BatchExport.MAX_DIAGRAMS)))
        assertEquals("2000 diagrams checked, no problems found. 1 not checked (at most 2000 per check).", DiagramCheck.summary(run(BatchExport.MAX_DIAGRAMS + 1)))
    }

    @Test
    fun theSummaryNamesTheFilesThatWereNotRead() {
        assertEquals("1 diagram checked, no problems found. 1 file over 1 MB not checked: a.md.", DiagramCheck.summary(DiagramCheck.Report(1, emptyList()), listOf("a.md")))
        assertTrue(DiagramCheck.summary(DiagramCheck.Report(0, emptyList()), List(6) { "$it" }).endsWith("6 files over 1 MB not checked: 0, 1, 2, 3, 4 and 1 more."))
    }

    @Test
    fun anUnknownTypeDoesNotRepeatTheDiagram() {
        val fake = object : DiagramCheck.Drawer by Fake() {
            override fun export(text: String, format: ExportFormat): CompletableFuture<ExportResult> =
                CompletableFuture.completedFuture(ExportResult.Failed(if ("long" in text) "x".repeat(301) else "No diagram type detected matching given configuration for text: $text"))
        }
        val problems = DiagramCheck.run(mmd("\n\nflowchrt secret", "long")) { fake }.problems
        assertEquals(3, problems[0].line)
        assertTrue(problems[0].message, "secret" !in problems[0].message && "No diagram type detected" in problems[0].message)
        assertEquals("x".repeat(300) + "...", problems[1].message)
    }

    private fun line(parsed: Int, text: String) = ParsedLines.toSource(parsed, text)

    @Test
    fun whatMermaidTakesOutIsCountedAgain() {
        assertEquals(2, line(2, "sequenceDiagram\nbad"))
        assertEquals(5, line(2, "---\ntitle: a\n---\nsequenceDiagram\nbad"))
        assertEquals(6, line(2, "---\r\ntitle: a\r\n---\r\n\r\nsequenceDiagram\r\nbad\r\n"))
        assertEquals(3, line(2, "%%{init: {}}%%\nsequenceDiagram\nbad"))
        assertEquals(5, line(2, "%%{init: {\n'theme': 'dark'\n}}%%\nsequenceDiagram\nbad"))
        assertEquals(5, line(2, "%% one\nsequenceDiagram\n\n  %% two\nbad\nmore"))
        assertEquals(6, line(3, "%% one\nsequenceDiagram\n\n  %% two\nbad\nmore"))
    }

    @Test
    fun aVeryLongDirectiveIsTakenOut() {
        assertEquals(3, line(2, "%%{init: {${"a".repeat(200_000)}}}%%\npie\nbad"))
        assertEquals(1, line(1, "%%{init: {${"a".repeat(200_000)}"))
    }

    @Test
    fun someTypesAreCountedInTheirOwnWay() {
        assertEquals(4, line(4, "%% one\nagentflow TD\n%% two\nbad"))
        assertEquals(4, line(2, "%% one\nflowchart TD\n%% two\nbad"))
        assertEquals(4, line(2, "sankey-beta\n\n\nbad"))
        assertEquals(4, line(4, "pie\n\n\nbad"))
        assertEquals(4, line(1, "---\na: b\n---\ngraph TD\nbad"))
        for (type in listOf("agentflow", "eventmodeling")) assertEquals(type, 3, line(3, "$type\n%% two\nbad"))
        assertEquals(3, line(2, "agentflows\n%% two\nbad"))
    }

    @Test
    fun aLineThatIsNotThereIsNotMadeUp() {
        assertNull(line(0, "pie"))
        assertNull(line(9, "pie\na"))
        assertEquals(2, line(3, "pie\na\n"))
        assertEquals(1, line(1, ""))
        assertEquals(1, line(1, "---\na: b"))
        assertNull(ParsedLines.of("Cannot read properties of undefined", "pie"))
        assertNull(ParsedLines.of("Parse error on line 99999999999999", "pie"))
        assertEquals(2, ParsedLines.of("Error parsing usecase diagram: no at line 2, column 5", "usecase\na"))
        assertEquals(2, ParsedLines.of("Parsing failed: Lexer error on line 2, column 5: no", "pie\na"))
    }
}
