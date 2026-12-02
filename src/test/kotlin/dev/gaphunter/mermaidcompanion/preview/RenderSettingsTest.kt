package dev.gaphunter.mermaidcompanion.preview

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import java.io.File

/** Pro render settings: layout, size limits and the project theme, with and without a license. */
class RenderSettingsTest : BasePlatformTestCase() {

    private val savedCheck = ProGate.licenseCheck

    override fun tearDown() {
        try {
            ProGate.licenseCheck = savedCheck
            DiagramLayout.current = DiagramLayout.DAGRE
            RenderLimits.current = RenderLimits.DEFAULT
        } finally {
            super.tearDown()
        }
    }

    private fun licensed(open: Boolean?) {
        ProGate.licenseCheck = { open }
    }

    fun `test without a license the defaults apply whatever was stored`() {
        licensed(true)
        DiagramLayout.current = DiagramLayout.ELK
        RenderLimits.current = RenderLimits(200_000, 2_000)
        assertEquals(DiagramLayout.ELK, DiagramLayout.effective())
        assertEquals(RenderLimits(200_000, 2_000), RenderLimits.effective())
        for (state in listOf(false, null)) {
            licensed(state)
            assertEquals(DiagramLayout.DAGRE, DiagramLayout.effective())
            assertEquals(RenderLimits.DEFAULT, RenderLimits.effective())
        }
    }

    fun `test layout ids match the page and unknown ids are dagre`() {
        assertEquals(listOf("dagre", "elk", "layered"), DiagramLayout.entries.map { it.id })
        val js = File("src/main/resources/preview/companion-preview.js").readText()
        assertTrue(js.contains("var LAYOUTS = ['dagre', 'elk', 'layered'];"))
        for (bad in listOf(null, "", "ELK", "grid", "dagre ")) assertEquals(DiagramLayout.DAGRE, DiagramLayout.fromId(bad))
    }

    fun `test limit ranges are the page's ranges`() {
        val js = File("src/main/resources/preview/companion-preview.js").readText()
        assertTrue(js.contains("maxTextSize: { def: ${RenderLimits.DEFAULT.maxTextSize}, min: ${RenderLimits.TEXT_RANGE.first}, max: ${RenderLimits.TEXT_RANGE.last} }"))
        assertTrue(js.contains("maxEdges: { def: ${RenderLimits.DEFAULT.maxEdges}, min: ${RenderLimits.EDGES_RANGE.first}, max: ${RenderLimits.EDGES_RANGE.last} }"))
    }

    fun `test limit input`() {
        val r = RenderLimits.EDGES_RANGE
        assertNull(RenderLimits.problem("Maximum edges", "50", r))
        assertNull(RenderLimits.problem("Maximum edges", " 800 ", r))
        assertNull(RenderLimits.problem("Maximum edges", "5000", r))
        for (bad in listOf("49", "5001", "0", "-1", "", " ", "1e3", "800px", "8.5", "abc", "99999999999999", "٣٠٠")) {
            val problem = RenderLimits.problem("Maximum edges", bad, r)
            assertNotNull("'$bad' accepted", problem)
            assertTrue(problem!!.startsWith("Maximum edges must be a whole number from 50 to 5000"))
        }
    }

    fun `test stored limits outside the range fall back and bad ones are refused`() {
        licensed(true)
        try {
            RenderLimits.current = RenderLimits(10, 500)
            fail("expected a refusal")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("maxTextSize"))
        }
        try {
            RenderLimits.current = RenderLimits(50_000, 5_001)
            fail("expected a refusal")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("maxEdges"))
        }
        // A hand-edited settings file with a value out of range reads back as the default.
        com.intellij.ide.util.PropertiesComponent.getInstance().setValue("dev.gaphunter.mermaidcompanion.maxEdges", 9_999, 500)
        assertEquals(500, RenderLimits.current.maxEdges)
    }

    fun `test project theme parsing`() {
        val ok = ProjectTheme.parse("""{ "extends": "blueprint", "themeVariables": { "primaryColor": "#123456", "fontSize": 14, "darkMode": true } }""")
        assertNotNull(ok.json)
        assertNull(ok.problem)

        // A byte order mark is dropped for the page too (JSON.parse rejects it).
        val bom = ProjectTheme.parse("﻿{\"themeVariables\": {\"primaryColor\": \"#fff\"}}")
        assertNotNull(bom.json)
        assertFalse(bom.json!!.startsWith("﻿"))

        // Not valid JSON for the page's JSON.parse, so not valid here either.
        for (bad in listOf(
            "", " ", "{", "null", "[]", "\"x\"", "42", "{themeVariables: {}}", "{'themeVariables': {}}",
            "{\"themeVariables\": {\"a\": \"b\"},}", "// c\n{\"themeVariables\": {\"a\": \"b\"}}", "{\"themeVariables\": {\"a\": \"b\"}} x",
            "{\"themeVariables\": {\"a\": NaN}}",
        )) {
            val r = ProjectTheme.parse(bad)
            assertNull("'$bad' accepted", r.json)
            assertNotNull(bad, r.problem)
        }
        assertEquals(".mermaid-theme.json has no \"themeVariables\" object and is ignored", ProjectTheme.parse("{}").problem)
        assertNull(ProjectTheme.parse("{\"themeVariables\": []}").json)
        assertNull(ProjectTheme.parse("{\"themeVariables\": {\"bad-name\": \"x\", \"v\": {\"o\": 1}}}").json)

        // Partly usable: applied, and the problem says how many were dropped.
        val partly = ProjectTheme.parse("{\"themeVariables\": {\"primaryColor\": \"#fff\", \"x-y\": \"1\", \"css\": \"red; } body {\"}}")
        assertNotNull(partly.json)
        assertTrue(partly.problem!!.startsWith("2 theme variable(s)"))

        // Unknown "extends": still applied from base, with a clear note.
        val ext = ProjectTheme.parse("{\"extends\": \"dark\", \"themeVariables\": {\"a\": \"b\"}}")
        assertNotNull(ext.json)
        assertTrue(ext.problem!!.contains("\"extends\" must be one of blueprint, high-contrast, monochrome"))
    }

    fun `test problems never repeat the file's content`() {
        for (text in listOf("{\"token\": \"SECRET-VALUE-123\"", "{\"themeVariables\": {\"SECRET\": {\"v\": \"SECRET-VALUE-123\"}}}",
            "{\"extends\": \"SECRET-VALUE-123\", \"themeVariables\": {\"a\": \"b\"}}")) {
            val problem = ProjectTheme.parse(text).problem
            assertNotNull(problem)
            assertFalse(problem, problem!!.contains("SECRET"))
        }
    }

    fun `test the starter theme is a valid theme`() {
        val r = ProjectTheme.parse(ProjectTheme.STARTER)
        assertNotNull(r.json)
        assertNull(r.problem)
    }

    fun `test project theme file is found at the root and only with a license`() {
        val dir = myFixture.tempDirFixture.findOrCreateDir(".")
        assertNull(ProjectTheme.load(null).json)
        val file = myFixture.tempDirFixture.createFile(ProjectTheme.FILE_NAME, ProjectTheme.STARTER)
        assertNotNull(ProjectTheme.load(file).json)
        val big = myFixture.tempDirFixture.createFile("big.json", "{\"themeVariables\": {\"a\": \"" + "x".repeat(ProjectTheme.MAX_BYTES) + "\"}}")
        assertTrue(ProjectTheme.load(big).problem!!.contains("larger than 64 KB"))
        assertNotNull(dir)
        licensed(false)
        assertNull(ProjectTheme.effective(project).json)
    }
}
