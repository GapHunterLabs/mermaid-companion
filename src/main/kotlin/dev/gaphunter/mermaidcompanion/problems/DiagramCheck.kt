package dev.gaphunter.mermaidcompanion.problems

import dev.gaphunter.mermaidcompanion.detection.MermaidFileDetector
import dev.gaphunter.mermaidcompanion.export.BatchExport
import dev.gaphunter.mermaidcompanion.export.DiagramExporter
import dev.gaphunter.mermaidcompanion.export.ExportResult
import dev.gaphunter.mermaidcompanion.markdown.MarkdownMermaidBlocks
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Pro: draws every diagram of a set of files with the bundled mermaid.js, the way the preview does, and lists the ones
 * that don't draw. Nothing is written. Pure but for the [Drawer] it is given.
 */
object DiagramCheck {

    /** One diagram: its [text] starts at line [firstLine] (from 1) of [file]. */
    data class Diagram(val file: Path, val firstLine: Int, val text: String)

    /** [line] is of the file, from 1. */
    data class Problem(val file: Path, val line: Int, val message: String)

    /** [checked] diagrams were drawn or failed to; [left] weren't tried, and [stopped] says why. */
    data class Report(val checked: Int, val problems: List<Problem>, val left: Int = 0, val stopped: String? = null)

    /** What draws the diagrams; closed and replaced when one of them never ends, since nothing else would draw after it. */
    interface Drawer : DiagramExporter, AutoCloseable {
        fun awaitReady(): Boolean
    }

    /** After this many diagrams that never end, the rest isn't tried: each one costs a full wait. */
    const val MAX_TIMEOUTS = 3
    const val EMPTY = "The diagram is empty."
    const val NOT_STARTED = "the hidden preview didn't start"
    const val CANCELED = "canceled"

    fun diagrams(sources: List<BatchExport.Source>): List<Diagram> = sources.flatMap { source ->
        val file = source.dir.resolve(source.name)
        when {
            MermaidFileDetector.isMermaidFile(source.name) -> listOf(Diagram(file, 1, source.text))
            BatchExport.isMarkdown(source.name) -> MarkdownMermaidBlocks.find(source.text).map { Diagram(file, it.line + 1, it.text) }
            else -> emptyList()
        }
    }

    fun run(
        diagrams: List<Diagram>,
        timeoutSeconds: Long = 60,
        isCanceled: () -> Boolean = { false },
        progress: (Int) -> Unit = {},
        newDrawer: () -> Drawer?,
    ): Report {
        val todo = diagrams.take(BatchExport.MAX_DIAGRAMS)
        val problems = ArrayList<Problem>()
        var drawer: Drawer? = null
        var timeouts = 0
        fun stop(at: Int, why: String) = Report(at, problems, diagrams.size - at, why)
        try {
            for ((i, diagram) in todo.withIndex()) {
                if (isCanceled()) return stop(i, CANCELED)
                progress(i)
                if (diagram.text.isBlank()) {
                    problems += Problem(diagram.file, diagram.firstLine, EMPTY)
                    continue
                }
                val ready = drawer ?: newDrawer()?.also { drawer = it }?.takeIf { it.awaitReady() } ?: return stop(i, NOT_STARTED)
                val failure = try {
                    (wait(ready.export(diagram.text, ExportFormat.SVG), timeoutSeconds, isCanceled) as? ExportResult.Failed)?.message
                } catch (e: TimeoutException) {
                    timeouts++
                    ready.close()
                    drawer = null
                    "It didn't draw within $timeoutSeconds s."
                } catch (e: ExecutionException) {
                    e.cause?.message ?: "It doesn't draw."
                }
                // Closing the page to cancel fails the diagram in flight: that isn't a problem of the diagram.
                if (isCanceled()) return stop(i, CANCELED)
                if (failure != null) {
                    problems += problem(diagram, failure)
                }
                if (timeouts == MAX_TIMEOUTS) return stop(i + 1, "$MAX_TIMEOUTS diagrams never ended")
            }
        } finally {
            drawer?.close()
        }
        val left = diagrams.size - todo.size
        return Report(todo.size, problems, left, if (left > 0) "at most ${BatchExport.MAX_DIAGRAMS} per check" else null)
    }

    /** Waits for [result] in short steps, so that canceling doesn't wait for a diagram that never ends; null when canceled. */
    private fun wait(result: Future<ExportResult>, timeoutSeconds: Long, isCanceled: () -> Boolean): ExportResult? {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        while (!isCanceled()) {
            try {
                return result.get(STEP_MILLIS, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                if (System.nanoTime() >= end) throw e
            }
        }
        return null
    }

    /** One line for the top of the list. [notRead] names the files left out for their size. */
    fun summary(report: Report, notRead: List<String> = emptyList()): String = buildString {
        append(count(report.checked, "diagram")).append(" checked, ")
        append(if (report.problems.isEmpty()) "no problems found." else "${report.problems.size} can't be drawn.")
        if (report.left > 0) append(" ${report.left} not checked (${report.stopped}).")
        if (notRead.isNotEmpty()) {
            append(" ${count(notRead.size, "file")} over 1 MB not checked: ${notRead.take(5).joinToString(", ")}")
            append(if (notRead.size > 5) " and ${notRead.size - 5} more." else ".")
        }
    }

    private fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"

    /** [failure] names a line of the diagram, which in a Markdown file isn't the line of the file. */
    private fun problem(diagram: Diagram, failure: String): Problem {
        val named = LINE.find(failure)?.groups?.get(1)
        val inDiagram = named?.value?.toIntOrNull()?.takeIf { it in 1..diagram.text.count { c -> c == '\n' } + 1 }
            ?: return Problem(diagram.file, diagram.firstLine + firstLineOf(diagram.text) - 1, short(failure))
        val line = diagram.firstLine + inDiagram - 1
        return Problem(diagram.file, line, short(failure.replaceRange(named.range, line.toString())))
    }

    private fun firstLineOf(text: String): Int = text.substring(0, text.length - text.trimStart().length).count { it == '\n' } + 1

    /** mermaid.js repeats the whole text of a diagram whose type it doesn't know, and its line, which the list shows. */
    private fun short(message: String): String {
        val unknown = "No diagram type detected"
        if (unknown in message) return "$unknown: the first line doesn't name a type mermaid.js knows."
        return if (message.length > MAX_MESSAGE) message.take(MAX_MESSAGE).trimEnd() + "..." else message
    }

    private val LINE = Regex("""\b(?:on|at) line (\d{1,9})\b""")
    private const val MAX_MESSAGE = 300
    private const val STEP_MILLIS = 200L
}
