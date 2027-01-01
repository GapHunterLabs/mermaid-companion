package dev.gaphunter.mermaidcompanion.sync

import dev.gaphunter.mermaidcompanion.export.AddExportCheckAction
import dev.gaphunter.mermaidcompanion.preview.ProjectTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/** The script for CI must say what the IDE says. Both look at the same files here; the script runs as a CI runs it. */
class ExportCheckScriptTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val dir: Path get() = tmp.root.toPath()
    private val script: Path by lazy { Files.write(Files.createTempDirectory("check").resolve("check.py"), AddExportCheckAction.script()) }

    private val image = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

    @Before
    fun needsPython() = assumeTrue("needs Python 3", PYTHON != null)

    private class Answer(val code: Int, val text: String)

    private fun run(vararg arguments: String): Answer {
        val process = ProcessBuilder(listOf(PYTHON!!, script.toString()) + arguments).directory(dir.toFile()).redirectErrorStream(true)
            .apply { environment()["PYTHONIOENCODING"] = "utf-8" }.start()
        val text = String(process.inputStream.readAllBytes(), Charsets.UTF_8)
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        assertFalse(text, "Traceback" in text)
        return Answer(process.exitValue(), text)
    }

    /** Texts that could be read differently by the two: each one is exported as it is, and as it was before a change. */
    private val texts = listOf(
        "flowchart TD\n  A --> B\n", "flowchart TD\r\n  A --> B\r\n", "flowchart TD\r  A --> B", "flowchart TD  \n  A --> B\t \n\n\n", "",
        "\n", "flowchart TD\n  A[\"ñandú ☕ 🚀\"] --> B\n", "flowchart TD\n  A[\"<svg x='1'>\"] --> B\n", "flowchart TD\n\u00A0A --> B\u00A0\n", "flowchart TD\n\u000CA\u000C\n\u2028B\n",
    )

    @Test
    fun bothSayTheSameOfEveryDiagram() {
        for ((i, text) in texts.withIndex()) {
            Files.write(dir.resolve("d$i.mmd"), text.toByteArray())
            Files.write(dir.resolve("d$i.svg"), ExportStamp.svgFile("<svg id=\"x\"></svg>", text))
            Files.write(dir.resolve("d$i.png"), ExportStamp.pngFile(image, "$text%% changed"))
        }
        compare(texts.indices.map { "d$it.mmd" }, stale = texts.size, current = texts.size)
    }

    /** Fences are where two readers of Markdown disagree first. */
    @Test
    fun bothFindTheSameBlocksInMarkdown() {
        val markdowns = listOf(
            "```mermaid\nA\n```\n\n~~~ MERMAID {.x}\nB\n~~~\n", "```mermaid\r\nA\r\n```\r\n```mermaid\r\nB\r\n````\r\n", "   ```mermaid\nA\n   ```\n    ```mermaid\nno\n    ```\n",
            "````md\n```mermaid\nno\n```\n````\n```mermaid\nA\n```\n", "```mermaid\nA\n~~~\n``\n```x\nstill A\n", "```mermaid", "```mermaid\n", "```mermaid\n```\n", "```mermaid `x`\nA\n```\n```mermaid\nB\n",
            "```mermaids\nno\n```\n```mermaid{init}\nA\n```\n", "~~~mermaid\nA\n~~~ x\n~~~~  \t\n", "text ```mermaid\n```mermaid\nA\n```", "```\tmermaid\nA\n```\n", "\n\n```mermaid\n\n\nA  \n\n```\n\n```mermaid\nB\n```",
        )
        var blocks = 0
        for ((i, markdown) in markdowns.withIndex()) {
            Files.write(dir.resolve("m$i.md"), markdown.toByteArray())
            val found = dev.gaphunter.mermaidcompanion.markdown.MarkdownMermaidBlocks.find(markdown)
            blocks += found.size
            for (block in found) {
                Files.write(dir.resolve("m$i-mermaid-${block.index}.svg"), ExportStamp.svgFile("<svg></svg>", block.text))
                Files.write(dir.resolve("m$i-mermaid-${block.index}.png"), ExportStamp.pngFile(image, block.text + "changed"))
            }
            // One more than there are: taken for a block by a reader that finds too many.
            Files.write(dir.resolve("m$i-mermaid-${found.size + 1}.svg"), ExportStamp.svgFile("<svg></svg>", "other"))
        }
        compare(markdowns.indices.map { "m$it.md" }, stale = blocks, current = blocks)
    }

    /** What the IDE and the script say of [names], file by file. */
    private fun compare(names: List<String>, stale: Int, current: Int) {
        val inIde = names.flatMap { name ->
            ExportCheck.check(dir, name, String(Files.readAllBytes(dir.resolve(name)), Charsets.UTF_8))
        }
        val answer = run()
        val told = answer.text.lines().filter { it.startsWith("stale ") }.map { it.removePrefix("stale").trim().substringBefore(':') }.toSet()
        assertEquals(inIde.filter { it.state == ExportCheck.State.STALE }.map { it.file.fileName.toString() }.toSet(), told)
        assertEquals(stale, told.size)
        assertTrue(answer.text, "$current exports up to date, $stale stale" in answer.text)
        assertEquals(1, answer.code)
    }

    /** A profile one of them accepts and the other rejects would leave a project half checked. */
    @Test
    fun bothAcceptTheSameProfiles() {
        Files.createDirectories(dir.resolve("docs/b"))
        val back = "\\\\"
        val profiles = listOf(
            """{"formats": ["svg"]}""" to true, """{"formats": ["png", "svg"], "folders": ["docs"]}""" to true, """{"formats": ["svg", "svg"], "folders": ["docs/", "docs/b", "."]}""" to true,
            """{}""" to false, """null""" to false, """[]""" to false, """"svg"""" to false, """{"formats": []}""" to false, """{"formats": "svg"}""" to false, """{"formats": ["SVG"]}""" to false,
            """{"formats": ["svg", "pdf"]}""" to false, """{"formats": [1]}""" to false, """{"formats": [null]}""" to false, """{"formats": [["svg"]]}""" to false, """{"folders": ["docs"]}""" to false,
            """{"formats": ["svg"], "folders": []}""" to false, """{"formats": ["svg"], "folders": null}""" to false, """{"formats": ["svg"], "folders": "docs"}""" to false,
            """{"formats": ["svg"], "folders": [""]}""" to false, """{"formats": ["svg"], "folders": ["/"]}""" to false, """{"formats": ["svg"], "folders": ["../docs"]}""" to false,
            """{"formats": ["svg"], "folders": ["docs/../.."]}""" to false, """{"formats": ["svg"], "folders": ["./docs"]}""" to false, """{"formats": ["svg"], "folders": ["/docs"]}""" to false,
            """{"formats": ["svg"], "folders": ["C:/docs"]}""" to false, """{"formats": ["svg"], "folders": ["docs${back}b"]}""" to false, """{"formats": ["svg"], "folders": ["docs//b"]}""" to false,
            """{"formats": ["svg"], "folder": ["docs"]}""" to false,
        )
        for ((exports, good) in profiles) {
            val text = "{\"exports\": $exports}"
            Files.writeString(dir.resolve(ProjectTheme.FILE_NAME), text)
            val inIde = ExportProfile.parse(text)
            assertEquals(exports, good, inIde.profile != null)
            assertEquals(exports, good, inIde.problem == null)
            val answer = run()
            assertEquals("$exports\n${answer.text}", if (good) 0 else 2, answer.code)
        }
    }

    @Test
    fun itAsksForWhatTheProfileAsks() {
        Files.createDirectories(dir.resolve("docs"))
        val text = "flowchart TD\n  A --> B\n"
        Files.writeString(dir.resolve("docs/a.mmd"), text)
        Files.writeString(dir.resolve("b.mmd"), text)
        Files.writeString(dir.resolve(ProjectTheme.FILE_NAME), """{"exports": {"formats": ["svg"], "folders": ["docs"]}}""")
        val missing = run()
        assertEquals(1, missing.code)
        assertTrue(missing.text, "missing  docs/a.svg" in missing.text && "b.svg" !in missing.text)
        Files.write(dir.resolve("docs/a.svg"), ExportStamp.svgFile("<svg></svg>", text))
        assertEquals(0, run().code)
        // From anywhere, with the project's folder as the argument.
        assertEquals(2, run("nowhere").code)
        assertEquals(0, run(dir.toString()).code)
    }

    private companion object {
        /** The first command that runs Python 3.8 or later; Windows has a "python3" that only opens its store. */
        val PYTHON: String? = listOf("python3", "python").firstOrNull { command ->
            try {
                val process = ProcessBuilder(command, "-c", "import sys; sys.exit(0 if sys.version_info >= (3, 8) else 1)").redirectErrorStream(true).start()
                process.inputStream.readAllBytes()
                process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0
            } catch (e: java.io.IOException) {
                false
            }
        }
    }
}
