package dev.gaphunter.mermaidcompanion.sync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class ExportStampTest {
    private val source = "flowchart TD\n  A[Zürich] --> B\n"
    private val stamp = ExportStamp.of(source)

    private fun png(width: Int = 3, height: Int = 2): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

    /** A fixed value: the check that runs outside the IDE has to get the same one. */
    @Test
    fun theFingerprintIsTheSha256OfTheText() {
        assertEquals("sha256-ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ExportStamp.of("abc"))
        assertEquals("sha256-e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", ExportStamp.of(""))
    }

    @Test
    fun whatGitOrAnEditorChangesAroundTheTextDoesNotCount() {
        val bom = 0xFEFF.toChar().toString()
        for (same in listOf(source.replace("\n", "\r\n"), source.replace("\n", "\r"), bom + source, source.trimEnd(), "$source\n\n", source.replace("\n", " \t\n"))) {
            assertEquals(stamp, ExportStamp.of(same))
        }
    }

    @Test
    fun whatChangesTheTextCounts() {
        for (other in listOf(source.replace("B", "C"), source.replace("Zürich", "Zurich"), source.replace("  A", "    A"), "\n$source", source.replace("\n  A", "\n\n  A"), "%% note\n$source", "")) {
            assertNotEquals(other, stamp, ExportStamp.of(other))
        }
    }

    @Test
    fun anSvgCarriesItOnItsRoot() {
        val svg = """<svg id="mermaid-diagram" viewBox="0 0 10 10"><text>A</text></svg>"""
        val stamped = ExportStamp.stampSvg(svg, source)
        assertEquals("""<svg data-mermaid-source="$stamp" id="mermaid-diagram" viewBox="0 0 10 10"><text>A</text></svg>""", stamped)
        assertEquals(stamp, ExportStamp.readSvg(stamped))
        assertNull(ExportStamp.readSvg(svg))
    }

    @Test
    fun stampingAgainReplacesTheOldOne() {
        val twice = ExportStamp.stampSvg(ExportStamp.stampSvg("<svg id=\"a\"/>", "old"), source)
        assertEquals(stamp, ExportStamp.readSvg(twice))
        assertEquals(1, Regex(ExportStamp.SVG_ATTRIBUTE).findAll(twice).count())
    }

    /** What an SVG optimizer or a formatter may do to the file. */
    @Test
    fun itIsStillFoundAfterTheRootIsRewritten() {
        assertEquals(stamp, ExportStamp.readSvg("<?xml version=\"1.0\"?>\n<!-- a > b -->\n<svg\n  aria-label=\"a > b\"\n  data-mermaid-source='$stamp'\n>\n</svg>"))
        assertEquals(stamp, ExportStamp.readSvg("<svg data-mermaid-source=\"$stamp\"/>"))
    }

    @Test
    fun aDiagramCanNotForgeIt() {
        val label = """<svg id="x"><text>&lt;svg data-mermaid-source="$stamp"&gt;</text><svg data-mermaid-source="$stamp"></svg></svg>"""
        assertNull(ExportStamp.readSvg(label))
        val inAValue = """<svg aria-label=' data-mermaid-source="$stamp"'></svg>"""
        assertNull(ExportStamp.readSvg(inAValue))
        assertTrue(ExportStamp.stampSvg(inAValue, "other").contains(inAValue.removePrefix("<svg")))
        assertEquals(stamp, ExportStamp.readSvg(ExportStamp.stampSvg(label, source)))
    }

    @Test
    fun aValueThatIsNotAFingerprintIsNotRead() {
        for (bad in listOf("", "sha256-", "sha256-abc", stamp.uppercase(), "$stamp ", stamp.dropLast(1), "${stamp}0", "sha512-" + "0".repeat(64))) {
            assertNull(bad, ExportStamp.readSvg("<svg data-mermaid-source=\"$bad\"></svg>"))
        }
    }

    @Test
    fun whatIsNotAnSvgIsLeftAlone() {
        for (text in listOf("", "<html></html>", "<svgx></svgx>", "<svg", "<svg ", "<svg id", "<svg id>", "<svg id=", "<svg id=x>", "<svg id=\"unclosed></svg>")) {
            assertEquals(text, ExportStamp.stampSvg(text, source))
            assertNull(ExportStamp.readSvg(text))
        }
    }

    /** An XML comment or a doctype before the root can name `<svg`, and a root can be very long. */
    @Test
    fun aLongOrOddFileIsReadToo() {
        val long = "<svg " + (1..20_000).joinToString(" ") { "data-a$it=\"${"x".repeat(20)}\"" } + "></svg>"
        assertEquals(stamp, ExportStamp.readSvg(ExportStamp.stampSvg(long, source)))
        assertNull(ExportStamp.readSvg("<svg " + "a".repeat(2_000_000)))
        assertEquals(stamp, ExportStamp.readSvg("<svgs/><svg data-mermaid-source=\"$stamp\"/>"))
    }

    @Test
    fun aPngCarriesItAndIsStillTheSameImage() {
        val plain = png()
        val stamped = ExportStamp.stampPng(plain, source)
        assertEquals(stamp, ExportStamp.readPng(stamped))
        assertNull(ExportStamp.readPng(plain))
        val image = ImageIO.read(ByteArrayInputStream(stamped))
        assertEquals(3 to 2, image.width to image.height)
        // Java's reader checks the CRC of a tEXt chunk it understands, and lists it in the metadata.
        val reader = ImageIO.getImageReadersByFormatName("png").next().apply { input = ImageIO.createImageInputStream(ByteArrayInputStream(stamped)) }
        val root = reader.getImageMetadata(0).getAsTree("javax_imageio_png_1.0")
        val entries = (0 until root.childNodes.length).map { root.childNodes.item(it) }.first { it.nodeName == "tEXt" }.childNodes
        assertEquals("mermaid-source" to stamp, entries.item(0).attributes.let { it.getNamedItem("keyword").nodeValue to it.getNamedItem("value").nodeValue })
    }

    /** The CRC of the chunk, computed again from its bytes. */
    @Test
    fun theChunkOfAPngIsWellFormed() {
        val stamped = ExportStamp.stampPng(png(), source)
        val length = java.nio.ByteBuffer.wrap(stamped, 33, 4).int
        assertEquals("mermaid-source".length + 1 + stamp.length, length)
        val crc = java.util.zip.CRC32().apply { update(stamped, 37, 4 + length) }.value.toInt()
        assertEquals(crc, java.nio.ByteBuffer.wrap(stamped, 41 + length, 4).int)
        assertArrayEquals(png().copyOfRange(33, png().size), stamped.copyOfRange(45 + length, stamped.size))
    }

    @Test
    fun aDamagedPngHasNone() {
        val stamped = ExportStamp.stampPng(png(), source)
        for (size in listOf(0, 7, 8, 32, 33, 40, 60)) assertNull("$size bytes", ExportStamp.readPng(stamped.copyOf(size)))
        // A chunk that says it is longer than the file, and one with a negative length.
        assertNull(ExportStamp.readPng(stamped.copyOf().also { it[33] = 0x7F }))
        assertNull(ExportStamp.readPng(stamped.copyOf().also { it[33] = 0xFF.toByte() }))
        val notPng = "GIF89a".toByteArray() + ByteArray(40)
        assertSame(notPng, ExportStamp.stampPng(notPng, source))
        assertNull(ExportStamp.readPng(notPng))
    }

    /** A PNG that went through another program can have other text before ours, or after the image. */
    @Test
    fun itIsFoundAmongOtherChunks() {
        val twoTexts = ExportStamp.stampPng(png(), source).let { one ->
            // The same file with another tEXt chunk in front, made by stamping and renaming its keyword.
            val other = ExportStamp.stampPng(one, "other")
            val at = 33 + 8
            other.copyOf().also { "Software-xxxxx".toByteArray().copyInto(it, at) }
        }
        assertEquals(stamp, ExportStamp.readPng(twoTexts))
    }

    @Test
    fun theTextItselfIsNeverInTheExport() {
        val secret = "flowchart TD\n  %% password hunter2\n  A --> B\n"
        assertFalse(ExportStamp.stampSvg("<svg></svg>", secret).contains("hunter2"))
        assertFalse(String(ExportStamp.stampPng(png(), secret), Charsets.ISO_8859_1).contains("hunter2"))
        assertTrue(ExportStamp.stampSvg("<svg></svg>", secret).contains(ExportStamp.of(secret)))
    }
}
