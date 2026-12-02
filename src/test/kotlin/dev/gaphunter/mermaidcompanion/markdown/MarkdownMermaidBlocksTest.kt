package dev.gaphunter.mermaidcompanion.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownMermaidBlocksTest {

    private fun texts(md: String) = MarkdownMermaidBlocks.find(md).map { it.text }

    @Test
    fun findsBacktickAndTildeBlocks() {
        val md = "# Title\n\n```mermaid\nflowchart TD\n  A --> B\n```\n\ntext\n\n~~~mermaid\npie\n  \"a\" : 1\n~~~\n"
        val blocks = MarkdownMermaidBlocks.find(md)
        assertEquals(listOf("flowchart TD\n  A --> B\n", "pie\n  \"a\" : 1\n"), blocks.map { it.text })
        assertEquals(listOf(1, 2), blocks.map { it.index })
        assertEquals(listOf(3, 10), blocks.map { it.line })
    }

    @Test
    fun infoStringRules() {
        for (info in listOf("mermaid", "Mermaid", "MERMAID", " mermaid", "mermaid  ", "mermaid {theme=dark}", "mermaid title=x", "mermaid\t")) {
            assertEquals(info, 1, texts("```$info\npie\n```\n").size)
        }
        for (info in listOf("", "mermaidx", "mmd", "js", "mermaid-js", "flowchart", "{mermaid}")) {
            assertEquals(info, 0, texts("```$info\npie\n```\n").size)
        }
        assertTrue(MarkdownMermaidBlocks.isMermaidInfo("mermaid{x}"))
        assertFalse(MarkdownMermaidBlocks.isMermaidInfo(""))
    }

    @Test
    fun fenceRules() {
        // Longer fences close only with one at least as long, of the same character.
        assertEquals(listOf("```\ninner\n```\n"), texts("````mermaid\n```\ninner\n```\n````\n"))
        assertEquals(listOf("pie\n~~~\n"), texts("```mermaid\npie\n~~~\n```\n"))
        // A closing fence may be longer and followed by spaces, but not by text.
        assertEquals(listOf("pie\n"), texts("```mermaid\npie\n`````   \n"))
        assertEquals(listOf("pie\n``` not a close\n"), texts("```mermaid\npie\n``` not a close\n```\n"))
        // Up to three spaces of indentation; four is an indented code block, not a fence.
        assertEquals(1, texts("   ```mermaid\npie\n   ```\n").size)
        assertEquals(0, texts("    ```mermaid\npie\n    ```\n").size)
        // Two backticks are inline code, and a backtick fence's info string can't hold a backtick.
        assertEquals(0, texts("``mermaid\npie\n``\n").size)
        assertEquals(0, texts("```mermaid `x`\npie\n```\n").size)
    }

    @Test
    fun unclosedEmptyAndCrlf() {
        assertEquals(listOf("pie\n  \"a\" : 1"), texts("```mermaid\npie\n  \"a\" : 1"))
        assertEquals(listOf(""), texts("```mermaid\n```\n"))
        assertEquals(listOf(""), texts("```mermaid"))
        assertEquals(listOf("pie\r\n"), texts("```mermaid\r\npie\r\n```\r\n"))
        assertEquals(emptyList<String>(), texts(""))
        assertEquals(emptyList<String>(), texts("no fences here\n"))
    }

    @Test
    fun otherFencesDoNotSwallowMermaidOnes() {
        val md = "```js\nconst a = '```mermaid'\n```\n```mermaid\npie\n```\n"
        assertEquals(listOf("pie\n"), texts(md))
        // A mermaid fence inside a longer non-mermaid fence is code, not a block.
        assertEquals(0, texts("````md\n```mermaid\npie\n```\n````\n").size)
    }

    @Test
    fun blockAtCoversTheFencesAndTheContentOnly() {
        val md = "intro\n```mermaid\npie\n```\noutro\n"
        val open = md.indexOf("```mermaid")
        val close = md.lastIndexOf("```")
        assertNull(MarkdownMermaidBlocks.blockAt(md, 0))
        assertNull(MarkdownMermaidBlocks.blockAt(md, open - 1))
        for (offset in listOf(open, open + 3, md.indexOf("pie"), close, close + 3)) {
            assertEquals("offset $offset", "pie\n", MarkdownMermaidBlocks.blockAt(md, offset)?.text)
        }
        assertNull(MarkdownMermaidBlocks.blockAt(md, md.indexOf("outro") + 1))
        assertNull(MarkdownMermaidBlocks.blockAt(md, -1))
        assertNull(MarkdownMermaidBlocks.blockAt(md, md.length + 5))
    }

    @Test
    fun previewFileNames() {
        val block = MarkdownMermaidBlocks.find("x\n```mermaid\npie\n```\n").single()
        val file = OpenMermaidBlockInPreviewAction.previewFile("README.md", block)
        assertEquals("README (line 2).mmd", file.name)
        assertFalse(file.isWritable)
        assertEquals("pie\n", file.content.toString())
        assertTrue(OpenMermaidBlockInPreviewAction.isMarkdown("a.MD"))
        assertTrue(OpenMermaidBlockInPreviewAction.isMarkdown("a.markdown"))
        assertFalse(OpenMermaidBlockInPreviewAction.isMarkdown("md"))
        assertFalse(OpenMermaidBlockInPreviewAction.isMarkdown("a.mdx"))
    }
}
