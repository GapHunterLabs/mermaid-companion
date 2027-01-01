package dev.gaphunter.mermaidcompanion.export

import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import dev.gaphunter.mermaidcompanion.sync.ExportStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture

class BatchExportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)

    /** Renders "fail" as a failure, "slow" never, anything else as an SVG or PNG naming the text. */
    private val fake = DiagramExporter { text, format ->
        when {
            text.contains("fail") -> CompletableFuture.completedFuture(ExportResult.Failed("Parse error on line 2"))
            text.contains("slow") -> CompletableFuture()
            format == ExportFormat.SVG -> CompletableFuture.completedFuture(ExportResult.Svg("<svg id=\"gap-hunter-mermaid-svg-7\"><text>${text.trim()}</text></svg>"))
            else -> CompletableFuture.completedFuture(ExportResult.Png(png))
        }
    }

    private fun dir(): Path = tmp.root.toPath()

    private fun source(name: String, text: String) = BatchExport.Source(dir(), name, text)

    private fun read(name: String) = Files.readString(dir().resolve(name))

    @Test
    fun mermaidFilesExportNextToThemselves() {
        val plan = BatchExport.plan(listOf(source("orders.mmd", "flowchart TD\n a\n"), source("flow.mermaid", "pie\n")), BatchExport.Options(setOf(ExportFormat.SVG, ExportFormat.PNG), false))
        val summary = BatchExport.run(plan, fake)
        assertEquals(4, summary.written)
        assertTrue(Files.exists(dir().resolve("orders.svg")))
        assertTrue(Files.exists(dir().resolve("orders.png")))
        assertTrue(Files.exists(dir().resolve("flow.svg")))
        // Normalized like Export on Save: the render id never leaks into the file.
        assertEquals("<svg id=\"mermaid-diagram\"><text>flowchart TD\n a</text></svg>", read("orders.svg"))
    }

    /** What the page says it drew is what the file is stamped with; without it there is no fingerprint to trust. */
    @Test
    fun eachFileSaysWhichTextItWasDrawnFrom() {
        val image = java.io.ByteArrayOutputStream().also {
            javax.imageio.ImageIO.write(java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()
        val exporter = DiagramExporter { text, format ->
            CompletableFuture.completedFuture(if (format == ExportFormat.SVG) ExportResult.Svg("<svg id=\"gap-hunter-mermaid-svg-7\"></svg>", text) else ExportResult.Png(image, text))
        }
        val text = "flowchart TD\n a\n"
        BatchExport.run(BatchExport.plan(listOf(source("orders.mmd", text)), BatchExport.Options(setOf(ExportFormat.SVG, ExportFormat.PNG), false)), exporter)
        assertEquals(ExportStamp.of(text), ExportStamp.readSvg(read("orders.svg")))
        assertTrue("the id is the stable one too", read("orders.svg").contains("id=\"mermaid-diagram\""))
        assertEquals(ExportStamp.of(text), ExportStamp.readPng(Files.readAllBytes(dir().resolve("orders.png"))))
    }

    @Test
    fun aSecondRunRewritesNothing() {
        val plan = BatchExport.plan(listOf(source("orders.mmd", "flowchart TD\n a\n")), BatchExport.Options(setOf(ExportFormat.SVG), false))
        BatchExport.run(plan, fake)
        val before = Files.getLastModifiedTime(dir().resolve("orders.svg"))
        val again = BatchExport.run(plan, fake)
        assertEquals(0, again.written)
        assertEquals(1, again.unchanged)
        assertEquals(before, Files.getLastModifiedTime(dir().resolve("orders.svg")))
    }

    @Test
    fun twoMermaidFilesWithTheSameBaseNameNeverOverwriteEachOther() {
        val plan = BatchExport.plan(
            listOf(source("flow.mmd", "flowchart TD\n first\n"), source("flow.mermaid", "flowchart TD\n second\n")),
            BatchExport.Options(setOf(ExportFormat.SVG), false),
        )
        val summary = BatchExport.run(plan, fake)

        assertEquals(1, summary.written)
        assertEquals("<svg id=\"mermaid-diagram\"><text>flowchart TD\n first</text></svg>", read("flow.svg"))
        val failure = summary.failures.single()
        assertTrue(failure, failure.contains("flow.mermaid") && failure.contains("flow.svg") && failure.contains("flow.mmd"))
    }

    @Test
    fun twoMarkdownFilesWithTheSameBaseNameKeepTheirImagesAndCopiesApart() {
        val plan = BatchExport.plan(
            listOf(source("doc.md", "# First\n\n```mermaid\nflowchart TD\n one\n```\n"), source("doc.markdown", "# Second\n\n```mermaid\nflowchart TD\n two\n```\n")),
            BatchExport.Options(setOf(ExportFormat.SVG), true),
        )
        val summary = BatchExport.run(plan, fake)

        assertTrue(read("doc-mermaid-1.svg"), read("doc-mermaid-1.svg").contains("TD\n one<"))
        assertEquals("# First\n\n![Mermaid diagram 1](doc-mermaid-1.svg)\n", read("doc.rendered.md"))
        assertEquals(summary.failures.toString(), 2, summary.failures.count { it.contains("doc.markdown") })
    }

    @Test
    fun aMermaidFileNamedLikeABlockImageDoesntOverwriteIt() {
        val plan = BatchExport.plan(
            listOf(source("doc.md", "```mermaid\nflowchart TD\n block\n```\n"), source("doc-mermaid-1.mmd", "flowchart TD\n file\n")),
            BatchExport.Options(setOf(ExportFormat.SVG), false),
        )
        val summary = BatchExport.run(plan, fake)

        assertTrue(read("doc-mermaid-1.svg"), read("doc-mermaid-1.svg").contains("TD\n block<"))
        val failure = summary.failures.single()
        assertTrue(failure, failure.contains("doc-mermaid-1.mmd") && failure.contains("doc-mermaid-1.svg"))
    }

    @Test
    fun aCopyNeverLinksToAnImageThatAnotherSourceWrote() {
        val plan = BatchExport.plan(
            listOf(source("doc-mermaid-1.mmd", "flowchart TD\n file\n"), source("doc.md", "intro\n```mermaid\nflowchart TD\n block\n```\n")),
            BatchExport.Options(setOf(ExportFormat.SVG), true),
        )
        val summary = BatchExport.run(plan, fake)

        assertTrue(read("doc-mermaid-1.svg"), read("doc-mermaid-1.svg").contains("TD\n file<"))
        // The block didn't get its image, so the copy keeps its code instead of showing the other diagram.
        assertEquals("intro\n```mermaid\nflowchart TD\n block\n```\n", read("doc.rendered.md"))
        assertEquals(summary.failures.toString(), 1, summary.failures.size)
    }

    @Test
    fun theSameFileListedTwiceIsExportedOnceWithoutAReport() {
        val plan = BatchExport.plan(
            listOf(source("flow.mmd", "flowchart TD\n a\n"), source("flow.mmd", "flowchart TD\n a\n")),
            BatchExport.Options(setOf(ExportFormat.SVG), false),
        )

        assertEquals(1, plan.jobs.size)
        assertEquals(emptyList<String>(), BatchExport.run(plan, fake).failures)
    }

    @Test
    fun namesThatDifferOnlyInCaseAreTreatedAsTheSameFile() {
        val plan = BatchExport.plan(
            listOf(source("Flow.mmd", "flowchart TD\n a\n"), source("flow.mermaid", "flowchart TD\n b\n")),
            BatchExport.Options(setOf(ExportFormat.SVG), false),
        )

        assertEquals(listOf("Flow.mmd"), plan.jobs.map { it.origin })
        assertEquals(1, plan.collisions.size)
    }

    @Test
    fun theSameNamesInDifferentFoldersDontCollide() {
        val other = tmp.newFolder("other").toPath()
        val plan = BatchExport.plan(
            listOf(source("flow.mmd", "flowchart TD\n here\n"), BatchExport.Source(other, "flow.mmd", "flowchart TD\n there\n")),
            BatchExport.Options(setOf(ExportFormat.SVG, ExportFormat.PNG), false),
        )
        val summary = BatchExport.run(plan, fake)

        assertEquals(4, summary.written)
        assertEquals(emptyList<String>(), summary.failures)
        assertTrue(Files.readString(other.resolve("flow.svg")).contains("TD\n there<"))
    }

    @Test
    fun aFailedDiagramLeavesItsPreviousExportAndIsReported() {
        Files.writeString(dir().resolve("broken.svg"), "<svg>old</svg>")
        val plan = BatchExport.plan(listOf(source("broken.mmd", "flowchart TD\n fail[\n"), source("ok.mmd", "pie\n")), BatchExport.Options(setOf(ExportFormat.SVG), false))
        val summary = BatchExport.run(plan, fake)
        assertEquals("<svg>old</svg>", read("broken.svg"))
        assertEquals(listOf("broken.mmd SVG: Parse error on line 2"), summary.failures)
        assertEquals(1, summary.written)
    }

    @Test
    fun aDiagramThatNeverRendersTimesOutAndTheRestGoOn() {
        val plan = BatchExport.plan(listOf(source("a.mmd", "slow\n"), source("b.mmd", "pie\n")), BatchExport.Options(setOf(ExportFormat.SVG), false))
        val summary = BatchExport.run(plan, fake, timeoutSeconds = 1)
        assertEquals(listOf("a.mmd SVG: didn't render within 1 s"), summary.failures)
        assertTrue(Files.exists(dir().resolve("b.svg")))
    }

    @Test
    fun theWrongFormatFromTheRendererIsNeverWritten() {
        val swapped = DiagramExporter { _, _ -> CompletableFuture.completedFuture(ExportResult.Png(png)) }
        val plan = BatchExport.plan(listOf(source("a.mmd", "pie\n")), BatchExport.Options(setOf(ExportFormat.SVG), false))
        val summary = BatchExport.run(plan, swapped)
        assertFalse(Files.exists(dir().resolve("a.svg")))
        assertEquals(1, summary.failures.size)
    }

    @Test
    fun markdownBlocksExportNumberedAndTheSourceIsNeverWritten() {
        val md = "# Doc\n\n```mermaid\npie\n```\n\ntext\n\n```mermaid\nflowchart TD\n  fail[\n```\n\n```mermaid\nsequenceDiagram\n```\n"
        Files.writeString(dir().resolve("README.md"), md)
        val plan = BatchExport.plan(listOf(source("README.md", md)), BatchExport.Options(setOf(ExportFormat.SVG), true))
        val summary = BatchExport.run(plan, fake)
        assertTrue(Files.exists(dir().resolve("README-mermaid-1.svg")))
        assertFalse(Files.exists(dir().resolve("README-mermaid-2.svg")))
        assertTrue(Files.exists(dir().resolve("README-mermaid-3.svg")))
        assertEquals(md, read("README.md"))
        // The copy: blocks with an image replaced, the failed one kept as code.
        assertEquals(
            "# Doc\n\n![Mermaid diagram 1](README-mermaid-1.svg)\n\ntext\n\n```mermaid\nflowchart TD\n  fail[\n```\n\n![Mermaid diagram 3](README-mermaid-3.svg)\n",
            read("README.rendered.md"),
        )
        assertEquals(1, summary.failures.size)
    }

    @Test
    fun markdownCopiesUsePngWhenOnlyPngIsExportedAndSurviveOddNames() {
        val md = "```mermaid\npie\n```\n"
        val plan = BatchExport.plan(listOf(source("my notes (v2).md", md)), BatchExport.Options(setOf(ExportFormat.PNG), true))
        BatchExport.run(plan, fake)
        assertTrue(Files.exists(dir().resolve("my notes (v2)-mermaid-1.png")))
        assertEquals("![Mermaid diagram 1](my%20notes%20%28v2%29-mermaid-1.png)\n", read("my notes (v2).rendered.md"))
    }

    @Test
    fun copiesOnlyStillRenderTheImagesTheyNeed() {
        val plan = BatchExport.plan(listOf(source("a.md", "```mermaid\npie\n```\n")), BatchExport.Options(emptySet(), true))
        BatchExport.run(plan, fake)
        assertTrue(Files.exists(dir().resolve("a-mermaid-1.svg")))
        assertEquals("![Mermaid diagram 1](a-mermaid-1.svg)\n", read("a.rendered.md"))
    }

    @Test
    fun crlfMarkdownKeepsItsLineBreaks() {
        val md = "intro\r\n```mermaid\r\npie\r\n```\r\noutro\r\n"
        val plan = BatchExport.plan(listOf(source("w.md", md)), BatchExport.Options(setOf(ExportFormat.SVG), true))
        BatchExport.run(plan, fake)
        assertEquals("intro\r\n![Mermaid diagram 1](w-mermaid-1.svg)\r\noutro\r\n", read("w.rendered.md"))
    }

    @Test
    fun whatIsNotADiagramIsSkipped() {
        val plan = BatchExport.plan(
            listOf(source("notes.md", "no diagrams\n"), source("a.rendered.md", "```mermaid\npie\n```\n"), source("x.txt", "pie\n")),
            BatchExport.Options(setOf(ExportFormat.SVG), true),
        )
        assertTrue(plan.jobs.isEmpty())
        assertTrue(plan.markdownCopies.isEmpty())
    }

    @Test
    fun nothingChosenIsRefusedUpFront() {
        try {
            BatchExport.plan(emptyList(), BatchExport.Options(emptySet(), false))
            throw AssertionError("expected a refusal")
        } catch (e: IllegalArgumentException) {
            assertEquals("Choose SVG, PNG or Markdown copies", e.message)
        }
    }

    @Test
    fun theNumberOfDiagramsIsCappedAndReported() {
        val md = (1..BatchExport.MAX_DIAGRAMS + 5).joinToString("") { "```mermaid\npie\n```\n" }
        val plan = BatchExport.plan(listOf(source("big.md", md)), BatchExport.Options(setOf(ExportFormat.SVG), false))
        assertEquals(BatchExport.MAX_DIAGRAMS, plan.jobs.size)
        assertEquals(5, plan.cut)
        val exact = (1..BatchExport.MAX_DIAGRAMS).joinToString("") { "```mermaid\npie\n```\n" }
        assertEquals(0, BatchExport.plan(listOf(source("big.md", exact)), BatchExport.Options(setOf(ExportFormat.SVG), false)).cut)
    }

    @Test
    fun cancelStopsBetweenDiagrams() {
        val plan = BatchExport.plan((1..5).map { source("d$it.mmd", "pie\n") }, BatchExport.Options(setOf(ExportFormat.SVG), false))
        var seen = 0
        val summary = BatchExport.run(plan, fake, isCanceled = { seen >= 2 }) { seen++ }
        assertEquals(2, summary.written)
    }
}
