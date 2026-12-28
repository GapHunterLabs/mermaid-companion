package dev.gaphunter.mermaidcompanion.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/** Export on Save refuses to write an export that another Mermaid file of the same folder writes too. */
class SyncWriterConflictTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val dir: Path get() = folder.root.toPath()

    private fun file(name: String) = Files.writeString(dir.resolve(name), "flowchart TD\n")

    @Test
    fun `a sibling with the other Mermaid extension writes the same export`() {
        file("flow.mmd")
        file("flow.mermaid")

        assertEquals("flow.mermaid", SyncWriter.conflictingSource(dir.resolve("flow.svg"), "flow.mmd", ExportFormat.SVG))
        assertEquals("flow.mmd", SyncWriter.conflictingSource(dir.resolve("flow.png"), "flow.mermaid", ExportFormat.PNG))
    }

    @Test
    fun `a sibling whose name differs only in case writes the same export`() {
        file("flow.mmd")
        file("FLOW.mermaid")

        assertEquals("FLOW.mermaid", SyncWriter.conflictingSource(dir.resolve("flow.svg"), "flow.mmd", ExportFormat.SVG))
    }

    @Test
    fun `files that export elsewhere, or aren't Mermaid files, are no conflict`() {
        file("flow.mmd")
        file("flow.md")
        file("flow.svg.mmd")
        file("other.mermaid")
        file("flow")
        Files.createDirectory(dir.resolve("flow.mermaid"))

        assertNull(SyncWriter.conflictingSource(dir.resolve("flow.svg"), "flow.mmd", ExportFormat.SVG))
    }

    @Test
    fun `a file alone, or in a folder that is gone, has no conflict`() {
        file("flow.mmd")

        assertNull(SyncWriter.conflictingSource(dir.resolve("flow.svg"), "flow.mmd", ExportFormat.SVG))
        assertNull(SyncWriter.conflictingSource(dir.resolve("gone").resolve("flow.svg"), "flow.mmd", ExportFormat.SVG))
    }
}
