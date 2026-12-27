package dev.gaphunter.mermaidcompanion.export

import dev.gaphunter.mermaidcompanion.export.BatchExport.Pick
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which files a batch export takes, which it leaves out for their size and says so, and which it skips. */
class BatchExportPickTest {

    private fun size(bytes: Long): () -> Long = { bytes }
    private val never: () -> Long = { throw AssertionError("the size of a file that can't be exported was read") }

    @Test
    fun `a Mermaid or Markdown file is exported up to exactly 1 MB, and left out one byte past it`() {
        for (name in listOf("flow.mmd", "flow.mermaid", "doc.md", "doc.markdown")) {
            assertEquals(name, Pick.EXPORT, BatchExport.pick(name, true, size(0)))
            assertEquals(name, Pick.EXPORT, BatchExport.pick(name, true, size(BatchExport.MAX_FILE_BYTES - 1)))
            assertEquals(name, Pick.EXPORT, BatchExport.pick(name, true, size(BatchExport.MAX_FILE_BYTES)))
            assertEquals(name, Pick.TOO_LARGE, BatchExport.pick(name, true, size(BatchExport.MAX_FILE_BYTES + 1)))
            assertEquals(name, Pick.TOO_LARGE, BatchExport.pick(name, true, size(Long.MAX_VALUE)))
        }
        assertEquals(1_000_000L, BatchExport.MAX_FILE_BYTES)
    }

    @Test
    fun `other files, the copies this export writes and files off the local disk are skipped without reading their size`() {
        for (name in listOf("notes.txt", "flow.svg", "flow.png", "doc.rendered.md", "README", "")) {
            assertEquals(name, Pick.SKIP, BatchExport.pick(name, true, never))
        }
        assertEquals(Pick.SKIP, BatchExport.pick("flow.mmd", false, never))
        assertEquals(Pick.SKIP, BatchExport.pick("doc.md", false, never))
    }

    @Test
    fun `the note names nothing when nothing was left out`() {
        assertEquals("", BatchExport.tooLargeNote(emptyList()))
    }

    @Test
    fun `the note names every file left out, up to ten`() {
        assertEquals("<br>1 file(s) over 1 MB left out: big.md.", BatchExport.tooLargeNote(listOf("big.md")))
        val ten = (1..10).map { "f$it.mmd" }
        assertEquals("<br>10 file(s) over 1 MB left out: " + ten.joinToString(", ") + ".", BatchExport.tooLargeNote(ten))
        val twelve = (1..12).map { "f$it.mmd" }
        assertEquals(
            "<br>12 file(s) over 1 MB left out: " + twelve.take(10).joinToString(", ") + " and 2 more.",
            BatchExport.tooLargeNote(twelve),
        )
    }

    @Test
    fun `a file name can't add markup to the notification`() {
        assertEquals(
            "<br>2 file(s) over 1 MB left out: &lt;img src=x&gt;.md, a&amp;b.mmd.",
            BatchExport.tooLargeNote(listOf("<img src=x>.md", "a&b.mmd")),
        )
    }
}
