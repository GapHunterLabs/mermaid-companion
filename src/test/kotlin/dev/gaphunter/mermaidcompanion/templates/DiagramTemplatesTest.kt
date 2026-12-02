package dev.gaphunter.mermaidcompanion.templates

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.gaphunter.mermaidcompanion.inspection.MermaidSyntaxChecker
import dev.gaphunter.mermaidcompanion.keywords.MermaidKeywordScanner
import dev.gaphunter.mermaidcompanion.keywords.MermaidKeywords
import java.io.File
import java.security.MessageDigest

/** File > New > Mermaid Diagram: one template per type, each one a diagram mermaid.js really renders. */
class DiagramTemplatesTest : BasePlatformTestCase() {

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.replace("\r\n", "\n").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private val verdicts: Map<String, List<String>> by lazy {
        File("src/test/resources/template-verdicts.tsv").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("file\t") }
            .associate { line -> line.split('\t').let { it[0] to it } }
    }

    fun `test every diagram type the plugin knows has a template`() {
        // zenuml is detected by name only: the bundled mermaid.js doesn't include its renderer.
        val types = MermaidKeywords.DIAGRAM_TYPES.values.toSet() - "zenuml"
        assertEquals(types, DiagramTemplates.ALL.map { it.id }.toSet())
        assertEquals("ids are unique", DiagramTemplates.ALL.size, DiagramTemplates.ALL.map { it.id }.toSet().size)
        assertEquals("names are unique", DiagramTemplates.ALL.size, DiagramTemplates.ALL.map { it.displayName }.toSet().size)
    }

    fun `test each template declares its own type and has no checker error`() {
        for (template in DiagramTemplates.ALL) {
            val text = DiagramTemplates.content(template.id)
            assertNotNull(template.id, text)
            assertEquals(template.id, template.id, MermaidKeywordScanner.scan(text!!).type)
            assertEquals(template.id, emptyList<Any>(), MermaidSyntaxChecker.check(text))
            assertTrue("${template.id} ends with a newline", text.endsWith("\n"))
        }
    }

    /** The verdicts were recorded from the exact text: a template edited afterwards fails until it is checked again. */
    fun `test mermaid js renders every template as it is now`() {
        assertEquals(DiagramTemplates.ALL.map { "${it.id}.mmd" }.toSet(), verdicts.keys)
        for (template in DiagramTemplates.ALL) {
            val row = verdicts.getValue("${template.id}.mmd")
            assertEquals(template.id, listOf("ok", "rendered", "True"), row.subList(1, 4))
            assertEquals("${template.id} changed after it was rendered", row[4], sha256(DiagramTemplates.content(template.id)!!))
        }
    }

    fun `test an unknown template id has no content`() {
        for (id in listOf("", "zenuml", "Flowchart", "../plugin", "flowchart.mmd", "/templates/flowchart")) {
            assertNull(id, DiagramTemplates.content(id))
        }
    }

    fun `test file names`() {
        val none: (String) -> Boolean = { false }
        assertNull(DiagramFileNames.problem("orders", none))
        assertNull(DiagramFileNames.problem("  orders  ", none))
        assertNull(DiagramFileNames.problem("o", none))
        assertNull(DiagramFileNames.problem("Diagrama de flujo ñ 図", none))
        assertEquals("orders.mmd", DiagramFileNames.withExtension("orders"))
        assertEquals("orders.mmd", DiagramFileNames.withExtension("orders.mmd"))
        assertEquals("orders.mermaid", DiagramFileNames.withExtension("orders.mermaid"))
        assertEquals("orders.MMD", DiagramFileNames.withExtension("orders.MMD"))
        assertEquals("orders.txt.mmd", DiagramFileNames.withExtension("orders.txt"))

        for (bad in listOf("", " ", ".mmd", ".mermaid", "a/b", "a\\b", "..", ".", "a:b", "a*b", "a?b", "a\"b", "a<b", "a>b", "a|b", "a\u0000b", "a\nb", "name.")) {
            assertNotNull("'$bad' accepted", DiagramFileNames.problem(bad, none))
        }
        // Length: 200 is the last accepted length.
        assertNull(DiagramFileNames.problem("a".repeat(200), none))
        assertNotNull(DiagramFileNames.problem("a".repeat(201), none))
        // An existing file is refused under the name it would really get.
        assertEquals("orders.mmd already exists", DiagramFileNames.problem("orders", setOf("orders.mmd")::contains))
        assertNull(DiagramFileNames.problem("orders", setOf("orders.mermaid")::contains))
    }

    fun `test create writes the template into a new file`() {
        val dir = myFixture.psiManager.findDirectory(myFixture.tempDirFixture.findOrCreateDir("diagrams"))!!
        val file = NewMermaidDiagramAction.create(dir, "orders", "sequence")
        assertEquals("orders.mmd", file.name)
        assertEquals(DiagramTemplates.content("sequence"), String(file.virtualFile.contentsToByteArray(), Charsets.UTF_8))
        assertEquals("mermaid", NewMermaidDiagramAction.create(dir, "flow.mermaid", "flowchart").virtualFile.extension)
    }

    fun `test create refuses an existing file, a bad name and an unknown template`() {
        val dir = myFixture.psiManager.findDirectory(myFixture.tempDirFixture.findOrCreateDir("diagrams2"))!!
        NewMermaidDiagramAction.create(dir, "orders", "flowchart")
        val before = String(dir.findFile("orders.mmd")!!.virtualFile.contentsToByteArray(), Charsets.UTF_8)
        assertFails { NewMermaidDiagramAction.create(dir, "orders", "sequence") }
        assertEquals("the existing file is untouched", before, String(dir.findFile("orders.mmd")!!.virtualFile.contentsToByteArray(), Charsets.UTF_8))
        assertFails { NewMermaidDiagramAction.create(dir, "a/b", "flowchart") }
        assertFails { NewMermaidDiagramAction.create(dir, "new", "no-such-type") }
        assertNull("nothing created for an unknown template", dir.findFile("new.mmd"))
    }

    private fun assertFails(block: () -> Unit) {
        try {
            block()
        } catch (e: IllegalArgumentException) {
            return
        }
        fail("expected IllegalArgumentException")
    }
}
