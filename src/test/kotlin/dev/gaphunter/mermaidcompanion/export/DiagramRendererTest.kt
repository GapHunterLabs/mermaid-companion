package dev.gaphunter.mermaidcompanion.export

import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import dev.gaphunter.mermaidcompanion.sync.ExportStamp
import org.junit.Assume
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * The hidden renderer with a real off-screen JCEF browser, the way batch export uses it. Runs off the UI thread, like
 * the export task. Skipped only where JCEF can't start (the build turns on headless JCEF for tests).
 */
class DiagramRendererTest : BasePlatformTestCase() {

    override fun runInDispatchThread(): Boolean = false

    private fun renderer(): DiagramRenderer {
        Assume.assumeTrue("JCEF is not available here", DiagramRenderer.isSupported())
        return DiagramRenderer(project, testRootDisposable)
    }

    private fun DiagramRenderer.svg(text: String) = export(text, ExportFormat.SVG).get(60, TimeUnit.SECONDS)

    /** A browser that is never shown still loads its page, and only the preview page counts as ready. */
    fun testTheHiddenPageLoadsWithoutBeingShown() {
        val r = renderer()
        assertTrue("the hidden page never became ready", r.awaitReady(60))
    }

    fun testSvgAndPngExportsComeBackInTheirFormat() {
        val r = renderer()
        assertTrue(r.awaitReady(60))
        val svg = r.svg("flowchart TD\n  start[Start] --> done[Done]\n")
        assertTrue(svg.toString(), svg is ExportResult.Svg)
        val markup = (svg as ExportResult.Svg).markup
        assertTrue(markup.trimStart().startsWith("<svg"))
        assertTrue(markup.contains("Start") && markup.contains("Done"))
        assertEquals("flowchart TD\n  start[Start] --> done[Done]\n", svg.source)
        val png = r.export("pie\n  \"a\" : 1\n  \"b\" : 2\n", ExportFormat.PNG).get(60, TimeUnit.SECONDS)
        assertTrue(png.toString(), png is ExportResult.Png)
        val bytes = (png as ExportResult.Png).bytes
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals("PNG", String(bytes, 1, 3))
        assertEquals("pie\n  \"a\" : 1\n  \"b\" : 2\n", png.source)
        // The file that is written is still an image, and says which text it is from.
        val file = ExportStamp.pngFile(bytes, png.source)
        assertEquals(ExportStamp.of(png.source!!), ExportStamp.readPng(file))
        assertNotNull(javax.imageio.ImageIO.read(file.inputStream()))
    }

    /** A broken diagram fails with mermaid's reason and the next one still exports. */
    fun testABrokenDiagramFailsAndTheQueueGoesOn() {
        val r = renderer()
        assertTrue(r.awaitReady(60))
        val broken = r.svg("flowchart TD\n  a[unclosed --> b\n")
        assertTrue(broken.toString(), broken is ExportResult.Failed)
        assertFalse((broken as ExportResult.Failed).message.isBlank())
        val after = r.svg("flowchart TD\n  ok --> fine\n")
        assertTrue(after.toString(), after is ExportResult.Svg && after.markup.contains("fine"))
    }

    /** Requests made together are drawn one at a time and each gets its own diagram, never the other's. */
    fun testRequestsMadeTogetherGetTheirOwnDiagram() {
        val r = renderer()
        val first = r.export("flowchart TD\n  alpha --> beta\n", ExportFormat.SVG)
        val second = r.export("flowchart TD\n  gamma --> delta\n", ExportFormat.SVG)
        val a = first.get(60, TimeUnit.SECONDS) as ExportResult.Svg
        val b = second.get(60, TimeUnit.SECONDS) as ExportResult.Svg
        assertTrue(a.markup.contains("alpha") && !a.markup.contains("gamma"))
        assertTrue(b.markup.contains("gamma") && !b.markup.contains("alpha"))
    }

    /** Closed before the page loads: the wait ends at once instead of running out its time. */
    fun testClosingBeforeReadyEndsTheWait() {
        val r = renderer()
        Disposer.dispose(r)
        val started = System.nanoTime()
        assertFalse(r.awaitReady(60))
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5))
    }

    /** An export draws a gantt chart's today line at the start of the day, so the same chart gives the same SVG. */
    fun testAnUnchangedGanttChartExportsTheSameSvgTwice() {
        val r = renderer()
        assertTrue(r.awaitReady(60))
        val gantt = "gantt\n  dateFormat YYYY-MM-DD\n  section Release\n  Plan :a1, 2020-01-01, 3d\n  Build :after a1, 5d\n"
        val first = r.svg(gantt)
        Thread.sleep(1_100) // the line sat on a continuous time scale: a second later it moved
        val second = r.svg(gantt)
        assertTrue(first.toString(), first is ExportResult.Svg)
        assertTrue(second.toString(), second is ExportResult.Svg)
        val markup = (first as ExportResult.Svg).markup
        assertTrue("the today line is still drawn", markup.contains("class=\"today\""))
        assertEquals(markup, (second as ExportResult.Svg).markup)
    }

    /** What the walkthrough checks on camera: a folder with a Markdown file and a diagram, exported with copies. */
    fun testBatchExportWithTheRealRendererWritesImagesAndTheCopy() {
        val r = renderer()
        assertTrue(r.awaitReady(60))
        val dir = Files.createTempDirectory("mermaid-batch")
        val md = "# Orders\n\n```mermaid\nflowchart TD\n  order --> ship\n```\n"
        Files.writeString(dir.resolve("README.md"), md)
        val sources = listOf(
            BatchExport.Source(dir, "README.md", md),
            BatchExport.Source(dir, "flow.mmd", "sequenceDiagram\n  Alice->>Bob: hi\n"),
        )
        val plan = BatchExport.plan(sources, BatchExport.Options(setOf(ExportFormat.SVG), true))
        val summary = BatchExport.run(plan, r)
        assertEquals(summary.failures.toString(), 0, summary.failures.size)
        assertEquals("two images and the Markdown copy", 3, summary.written)
        assertTrue(Files.readString(dir.resolve("README-mermaid-1.svg")).contains("ship"))
        assertTrue(Files.readString(dir.resolve("flow.svg")).contains("Alice"))
        assertEquals("# Orders\n\n![Mermaid diagram 1](README-mermaid-1.svg)\n", Files.readString(dir.resolve("README.rendered.md")))
        assertEquals(md, Files.readString(dir.resolve("README.md")))
    }

    /** A renderer that can't be built is reported, never thrown out of the action. */
    fun testARendererThatCantBeBuiltIsReportedNotThrown() {
        val none: String? = BatchExportAction.startRenderer(project) { throw IllegalStateException("no browser") }
        assertNull(none)
        assertEquals("built", BatchExportAction.startRenderer(project) { "built" })
    }
}
