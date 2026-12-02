package dev.gaphunter.mermaidcompanion.export

import com.intellij.ide.util.PropertiesComponent
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** "Export Mermaid Diagrams" remembers its last choices; the first time only SVG is on. */
class BatchExportChoicesTest : BasePlatformTestCase() {
    private val keys = listOf("svg", "png", "markdownCopies").map { "dev.gaphunter.mermaidcompanion.batch.$it" }

    override fun tearDown() {
        try {
            keys.forEach { PropertiesComponent.getInstance().unsetValue(it) }
        } finally {
            super.tearDown()
        }
    }

    fun `test defaults and round trip`() {
        keys.forEach { PropertiesComponent.getInstance().unsetValue(it) }
        assertTrue(BatchExportChoices.svg)
        assertFalse(BatchExportChoices.png)
        assertFalse(BatchExportChoices.markdownCopies)
        BatchExportChoices.svg = false
        BatchExportChoices.png = true
        BatchExportChoices.markdownCopies = true
        assertFalse(BatchExportChoices.svg)
        assertTrue(BatchExportChoices.png)
        assertTrue(BatchExportChoices.markdownCopies)
        // The walkthrough seeds this exact key and value.
        assertEquals("true", PropertiesComponent.getInstance().getValue("dev.gaphunter.mermaidcompanion.batch.markdownCopies"))
    }
}
