package dev.gaphunter.mermaidcompanion.sync

import dev.gaphunter.mermaidcompanion.export.BatchExport
import dev.gaphunter.mermaidcompanion.sync.ExportCheck.State.CURRENT
import dev.gaphunter.mermaidcompanion.sync.ExportCheck.State.STALE
import dev.gaphunter.mermaidcompanion.sync.ExportCheck.State.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

class ExportCheckTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val dir: Path get() = tmp.root.toPath()

    private val old = "flowchart TD\n  A --> B\n"
    private val now = "flowchart TD\n  A --> C\n"
    private val image = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

    private fun svg(name: String, source: String?) = Files.write(dir.resolve(name), ExportStamp.svgFile("<svg id=\"x\"></svg>", source))
    private fun png(name: String, source: String?) = Files.write(dir.resolve(name), ExportStamp.pngFile(image, source))
    private fun states(name: String, text: String) = ExportCheck.check(dir, name, text).associate { it.file.fileName.toString() to it.state }

    @Test
    fun anExportOfAnEarlierTextIsStale() {
        svg("flow.svg", old)
        png("flow.png", now)
        assertEquals(mapOf("flow.svg" to STALE, "flow.png" to CURRENT), states("flow.mmd", now))
        assertEquals(mapOf("flow.svg" to CURRENT, "flow.png" to STALE), states("flow.mmd", old.replace("\n", "\r\n")))
        assertEquals(listOf(dir.resolve("flow.svg")), ExportCheck.stale(dir, "flow.mmd", now).map { it.file })
    }

    @Test
    fun anExportThatDoesNotSayIsNeverCalledStale() {
        svg("flow.svg", null)
        Files.write(dir.resolve("flow.png"), byteArrayOf(1, 2, 3))
        assertEquals(mapOf("flow.svg" to UNKNOWN, "flow.png" to UNKNOWN), states("flow.mmd", now))
        Files.write(dir.resolve("flow.svg"), ByteArray(0))
        assertEquals(UNKNOWN, states("flow.mmd", now)["flow.svg"])
        assertEquals(emptyList<ExportCheck.Export>(), ExportCheck.stale(dir, "flow.mmd", now))
    }

    @Test
    fun whatIsNotThereIsNotListed() {
        assertEquals(emptyMap<String, ExportCheck.State>(), states("flow.mmd", now))
        Files.createDirectory(dir.resolve("flow.svg"))
        svg("other.svg", old)
        assertEquals(emptyMap<String, ExportCheck.State>(), states("flow.mmd", now))
        assertEquals(emptyMap<String, ExportCheck.State>(), states("flow.txt", now))
        assertEquals(emptyMap<String, ExportCheck.State>(), ExportCheck.check(dir.resolve("gone"), "flow.mmd", now).associate { it.file.toString() to it.state })
    }

    /** `flow.mmd` and `flow.mermaid` both export to `flow.svg`: the export of one isn't an old export of the other. */
    @Test
    fun theExportOfAnotherSourceIsNotStale() {
        Files.writeString(dir.resolve("flow.mmd"), now)
        Files.writeString(dir.resolve("flow.mermaid"), old)
        svg("flow.svg", old)
        assertEquals(UNKNOWN, states("flow.mmd", now)["flow.svg"])
        assertEquals(CURRENT, states("flow.mermaid", old)["flow.svg"])
        svg("flow.svg", "pie\n")
        assertEquals(STALE, states("flow.mmd", now)["flow.svg"])
    }

    @Test
    fun eachMarkdownBlockIsComparedWithItsOwnImage() {
        val markdown = "# Docs\n\n```mermaid\n$old```\n\n~~~mermaid\n$now~~~\n\n```mermaid\npie\n```\n"
        svg("README-mermaid-1.svg", old)
        svg("README-mermaid-2.svg", old)
        png("README-mermaid-2.png", now)
        assertEquals(mapOf("README-mermaid-1.svg" to CURRENT, "README-mermaid-2.svg" to STALE, "README-mermaid-2.png" to CURRENT), states("README.md", markdown))
        // A block added on top moves every number: each image is now the one of another block.
        val moved = markdown.replace("# Docs\n", "# Docs\n\n```mermaid\ngantt\n```\n")
        assertEquals(STALE, states("README.md", moved)["README-mermaid-1.svg"])
        assertEquals(CURRENT, states("README.md", moved.replace(now, old))["README-mermaid-2.svg"])
        svg("README.rendered-mermaid-1.svg", "other")
        assertEquals(emptyMap<String, ExportCheck.State>(), states("README.rendered.md", markdown))
    }

    /** The fingerprint is read from the start of the file, however long the export is. */
    @Test
    fun aHugeExportIsReadToo() {
        val body = "<path d=\"" + "M0 0 ".repeat(200_000) + "\"/>"
        Files.write(dir.resolve("flow.svg"), ExportStamp.svgFile("<svg id=\"x\">$body</svg>", old))
        assertEquals(STALE, states("flow.mmd", now)["flow.svg"])
    }

    /** Exporting again touches the stale files and no other, and then nothing is stale. */
    @Test
    fun exportingAgainDrawsOnlyTheStaleOnes() {
        svg("flow.svg", old)
        val source = BatchExport.Source(dir, "flow.mmd", now)
        val plan = BatchExport.planAgain(source, ExportCheck.stale(dir, source.name, source.text).map { it.file }.toSet())
        assertEquals(listOf(mapOf(ExportFormat.SVG to dir.resolve("flow.svg"))), plan.jobs.map { it.targets })
        assertTrue(plan.markdownCopies.isEmpty())
        assertEquals(0, BatchExport.planAgain(source, emptySet()).jobs.size)
        assertEquals(0, BatchExport.planAgain(source, setOf(dir.resolve("other.svg"))).jobs.size)

        val markdown = BatchExport.Source(dir, "README.md", "```mermaid\n$old```\n```mermaid\n$now```\n")
        val second = setOf(dir.resolve("README-mermaid-2.png"))
        assertEquals(listOf(now to second), BatchExport.planAgain(markdown, second).jobs.map { it.text to it.targets.values.toSet() })
    }
}
