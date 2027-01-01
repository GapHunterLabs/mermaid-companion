package dev.gaphunter.mermaidcompanion.problems

import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.gaphunter.mermaidcompanion.export.BatchExport
import dev.gaphunter.mermaidcompanion.export.DiagramExporter
import dev.gaphunter.mermaidcompanion.export.DiagramRenderer
import dev.gaphunter.mermaidcompanion.templates.DiagramTemplates
import org.junit.Assume
import java.nio.file.Path

/** The check with the real mermaid.js in a hidden browser. Skipped only where JCEF can't start. */
class DiagramCheckBrowserTest : BasePlatformTestCase() {
    private val dir = Path.of("docs").toAbsolutePath()

    override fun runInDispatchThread(): Boolean = false

    private fun check(vararg sources: Pair<String, String>): DiagramCheck.Report {
        Assume.assumeTrue("JCEF is not available here", DiagramRenderer.isSupported())
        return DiagramCheck.run(DiagramCheck.diagrams(sources.map { BatchExport.Source(dir, it.first, it.second) })) {
            val page = DiagramRenderer(project, testRootDisposable)
            object : DiagramCheck.Drawer, DiagramExporter by page {
                override fun awaitReady() = page.awaitReady(60)
                override fun close() = Disposer.dispose(page)
            }
        }
    }

    fun testEveryTypeDraws() {
        val report = check(*DiagramTemplates.ALL.map { "${it.id}.mmd" to DiagramTemplates.content(it.id)!! }.toTypedArray())
        assertEquals(DiagramCheck.Report(32, emptyList()), report)
    }

    /** mermaid.js counts lines after taking things out: with all of them in front, the line is still the one of the file. */
    fun testTheLineOfAnErrorIsTheOneOfTheFile() {
        val before = "---\ntitle: a\n---\n%%{init: {\n  'theme': 'dark'\n}}%%\n%% one\n"
        val bodies = mapOf(
            "flowchart" to "flowchart TD\n  %% two\n  a --> b\n\n  c --> --> d\n  e --> f\n",
            "swimlane" to "swimlane-beta\n  %% two\n  a --> b\n\n  c --> --> d\n  e --> f\n",
            "agentflow" to "agentflow TB\n  %% two\n  a --> b\n\n  c --> --> d\n  e --> f\n",
            "sequence" to "sequenceDiagram\n  %% two\n  A->>B: hi\n\n  A->>: hi\n  B->>A: ok\n",
            "class" to "classDiagram\n  %% two\n  class A\n\n  A <|-- \n  class B\n",
            "state" to "stateDiagram-v2\n  %% two\n  a --> b\n\n  b --> --> c\n  c --> d\n",
            "er" to "erDiagram\n  %% two\n  A ||--o{ B : has\n\n  A ||--xx B : has\n  B ||--o{ C : has\n",
            "pie" to "pie\n  %% two\n  \"a\" : 1\n\n  \"b\" 2 2\n  \"c\" : 3\n",
        )
        val report = check(*bodies.map { "${it.key}.mmd" to before + it.value }.toTypedArray(), "a.md" to "# A\n\n```mermaid\n" + bodies["sequence"] + "```\n")
        println(report.problems.joinToString("\n") { "${it.file.fileName}:${it.line} ${it.message}" })
        assertEquals(bodies.keys.map { "$it.mmd:12" } + "a.md:8", report.problems.map { "${it.file.fileName}:${it.line}" })
        for (problem in report.problems) assertTrue(problem.message, Regex("(on|at) line ${problem.line}\\b").containsMatchIn(problem.message))
    }

    /**
     * Every type, with one line its parser can't read. Whatever is in front of the diagram or inside it, and whatever
     * that parser does with it, the line in the list is the line of the file.
     */
    fun testTheLineIsRightForEveryType() {
        val fronts = mapOf(
            "plain" to "", "blank" to "\n\n", "matter" to "---\ntitle: a\n---\n", "directive" to "%%{init: {\n  'theme':\n  'dark'\n}}%%\n",
            "comment" to "%% one\n%% two\n", "all" to "---\ntitle: a\n---\n%%{init: {\n  'theme': 'dark'\n}}%%\n\n%% one\n",
        )
        val insides = mapOf("none" to "", "comments" to "%% in\n\n  %% side\n", "directive" to "%%{wrap}%%\n")
        val expected = LinkedHashMap<String, Int>()
        val sources = ArrayList<Pair<String, String>>()
        for (template in DiagramTemplates.ALL) for ((f, front) in fronts) for ((i, inside) in insides) {
            val before = front + DiagramTemplates.content(template.id)!!.trimEnd() + "\n" + inside
            val name = "${template.id}.$f.$i.mmd"
            expected[name] = before.count { it == '\n' } + 1
            sources += name to before + "  ]] }} nope ((\n%% t\n%% a\n%% i\n%% l\n"
        }
        val found = check(*sources.toTypedArray()).problems.associateBy { it.file.fileName.toString() }
        val wrong = ArrayList<String>()
        var compared = 0
        for ((name, line) in expected) {
            val problem = found[name]
            if (problem == null || !Regex("(on|at) line").containsMatchIn(problem.message)) {
                println("NOLINE $name ${problem?.message?.take(90)}")
                continue
            }
            compared++
            if (problem.line != line || "line $line" !in problem.message) wrong += "$name expected $line got ${problem.line} ${Regex("on line \\d+").find(problem.message)?.value}"
        }
        println(wrong.joinToString("\n") { "WRONG $it" })
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
        assertTrue("only $compared compared", compared >= 500)
    }
}
