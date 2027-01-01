package dev.gaphunter.mermaidcompanion.sync

import dev.gaphunter.mermaidcompanion.detection.MermaidFileDetector
import dev.gaphunter.mermaidcompanion.export.BatchExport
import dev.gaphunter.mermaidcompanion.markdown.MarkdownMermaidBlocks
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Tells which exports of a file were drawn from an earlier version of it, by the fingerprint each one carries (see
 * [ExportStamp]). Nothing is drawn and nothing is written. It looks only at the files the exports are named after:
 * `orders.svg` and `orders.png` for `orders.mmd`, `<file>-mermaid-<n>` for the blocks of a Markdown file.
 */
object ExportCheck {
    enum class State {
        /** Drawn from the text the source has now. */
        CURRENT,

        /** Drawn from another text. */
        STALE,

        /** It doesn't say: it comes from another tool, from a version without fingerprints, or can't be read. */
        UNKNOWN,
    }

    data class Export(val file: Path, val format: ExportFormat, val state: State)

    /** The fingerprint is at the start of the file, so a large export isn't read whole. */
    private const val HEAD_BYTES = 256 * 1024

    /** The exports that exist for the file called [name] in [dir], whose text is [text]. */
    fun check(dir: Path, name: String, text: String): List<Export> = when {
        MermaidFileDetector.isMermaidFile(name) -> ExportFormat.entries.mapNotNull { format ->
            val target = SyncWriter.targetFor(dir, name, format) ?: return@mapNotNull null
            check(target, format, text) { SyncWriter.conflictingSource(target, name, format)?.let { readText(dir.resolve(it)) } }
        }
        // A copy with images has no blocks of its own to compare.
        BatchExport.isMarkdown(name) && !name.endsWith(".rendered.md") -> MarkdownMermaidBlocks.find(text).flatMap { block ->
            ExportFormat.entries.mapNotNull { format ->
                check(dir.resolve(BatchExport.blockImageName(name, block.index, format)), format, block.text) { null }
            }
        }
        else -> emptyList()
    }

    fun stale(dir: Path, name: String, text: String): List<Export> = check(dir, name, text).filter { it.state == State.STALE }

    /** [otherSource]: the text of another file that exports to [target] too; an export of that one isn't stale. */
    private fun check(target: Path, format: ExportFormat, text: String, otherSource: () -> String?): Export? {
        if (!Files.isRegularFile(target)) return null
        val stamp = stampOf(target, format)
        val state = when {
            stamp == null -> State.UNKNOWN
            stamp == ExportStamp.of(text) -> State.CURRENT
            otherSource()?.let { ExportStamp.of(it) } == stamp -> State.UNKNOWN
            else -> State.STALE
        }
        return Export(target, format, state)
    }

    /** The fingerprint the export [file] carries, or null. */
    fun stampOf(file: Path, format: ExportFormat): String? = try {
        val head = Files.newInputStream(file).use { it.readNBytes(HEAD_BYTES) }
        when (format) {
            ExportFormat.SVG -> ExportStamp.readSvg(String(head, Charsets.UTF_8))
            ExportFormat.PNG -> ExportStamp.readPng(head)
        }
    } catch (e: IOException) {
        null
    }

    private fun readText(file: Path): String? = try {
        if (Files.size(file) > BatchExport.MAX_FILE_BYTES) null else String(Files.readAllBytes(file), Charsets.UTF_8)
    } catch (e: IOException) {
        null
    }
}
