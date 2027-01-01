package dev.gaphunter.mermaidcompanion.export

import dev.gaphunter.mermaidcompanion.detection.MermaidFileDetector
import dev.gaphunter.mermaidcompanion.markdown.MarkdownMermaidBlocks
import dev.gaphunter.mermaidcompanion.markdown.OpenMermaidBlockInPreviewAction
import dev.gaphunter.mermaidcompanion.sync.ExportFormat
import dev.gaphunter.mermaidcompanion.sync.ExportStamp
import dev.gaphunter.mermaidcompanion.sync.SyncWriter
import dev.gaphunter.mermaidcompanion.sync.WriteResult
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** One diagram rendered to one format, or why it couldn't be. */
sealed interface ExportResult {
    /** [source] is the text the page drew it from; null when it didn't say. */
    class Svg(val markup: String, val source: String? = null) : ExportResult
    class Png(val bytes: ByteArray, val source: String? = null) : ExportResult
    data class Failed(val message: String) : ExportResult
}

/** Renders diagram text the way the preview does (theme, look, layout, limits, project theme). */
fun interface DiagramExporter {
    fun export(text: String, format: ExportFormat): CompletableFuture<ExportResult>
}

/**
 * Pro: exports every diagram of a set of files at once. `.mmd`/`.mermaid` files export next to themselves under the
 * same names Export on Save uses (`orders.mmd` -> `orders.svg`); each ```mermaid block of a Markdown file exports
 * as `<file>-mermaid-<n>.svg`, numbered in order. With [Options.markdownCopies] each Markdown file also gets a
 * `<file>.rendered.md` copy whose blocks are replaced by their images, for places that don't draw Mermaid. A file is
 * rewritten only when its bytes change, a diagram that fails to render leaves its previous export alone, and the
 * Markdown source is never written. Two sources that export to the same file (`flow.mmd` and `flow.mermaid`) never
 * overwrite each other: the first one keeps it, and the summary names the other.
 */
object BatchExport {

    data class Options(val formats: Set<ExportFormat>, val markdownCopies: Boolean)

    data class Source(val dir: Path, val name: String, val text: String)

    /** One diagram to export: its text, where it came from (for messages) and the file each format goes to. */
    data class Job(val text: String, val origin: String, val targets: Map<ExportFormat, Path>)

    /**
     * [cut]: diagrams left out because the selection had more than [MAX_DIAGRAMS]. [collisions]: one line for each
     * file a source didn't get because an earlier source exports there too. [copyImages]: for each Markdown copy,
     * the images of its own blocks, the only ones it may link to.
     */
    data class Plan(
        val jobs: List<Job>,
        val markdownCopies: Map<Path, (Map<Int, String>) -> String>,
        val cut: Int = 0,
        val collisions: List<String> = emptyList(),
        val copyImages: Map<Path, Set<Path>> = emptyMap(),
    )

    /** At most this many diagrams per run: a bigger selection is cut, and the summary says so. */
    const val MAX_DIAGRAMS = 2_000

    /** A file over this size is left out, and the summary names it. */
    const val MAX_FILE_BYTES = 1_000_000L

    /** What a batch export does with one file it finds in the selection. */
    enum class Pick { EXPORT, TOO_LARGE, SKIP }

    /**
     * A Mermaid or Markdown file on the local disk is exported, or left out when it's over [MAX_FILE_BYTES]. Anything
     * else is skipped without a word: other files, a Markdown copy this export wrote, a file in an archive. [length]
     * is read only for a file that could be exported.
     */
    fun pick(name: String, local: Boolean, length: () -> Long): Pick = when {
        !(MermaidFileDetector.isMermaidFile(name) || isMarkdown(name)) || name.endsWith(".rendered.md") || !local -> Pick.SKIP
        length() > MAX_FILE_BYTES -> Pick.TOO_LARGE
        else -> Pick.EXPORT
    }

    /** The line of a summary that names the files left out for their size, or nothing when there are none. */
    fun tooLargeNote(names: List<String>): String {
        if (names.isEmpty()) return ""
        val shown = names.take(10).joinToString(", ") { escapeHtml(it) }
        val more = if (names.size > 10) " and ${names.size - 10} more" else ""
        return "<br>${names.size} file(s) over 1 MB left out: $shown$more."
    }

    private fun escapeHtml(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun isMarkdown(name: String): Boolean = OpenMermaidBlockInPreviewAction.isMarkdown(name)

    fun blockImageName(markdownName: String, index: Int, format: ExportFormat): String =
        "${markdownName.substringBeforeLast('.', markdownName)}-mermaid-$index.${format.extension}"

    fun renderedMarkdownName(markdownName: String): String = "${markdownName.substringBeforeLast('.', markdownName)}.rendered.md"

    fun plan(sources: List<Source>, options: Options): Plan {
        require(options.formats.isNotEmpty() || options.markdownCopies) { "Choose SVG, PNG or Markdown copies" }
        val jobs = ArrayList<Job>()
        val copies = LinkedHashMap<Path, (Map<Int, String>) -> String>()
        val copyImages = HashMap<Path, Set<Path>>()
        val collisions = ArrayList<String>()
        val seen = HashSet<Path>()
        // Two sources that export to one file would overwrite each other: the first keeps it, the next is reported.
        // Compared without regard to case, since the file systems of Windows and macOS ignore it.
        val owners = HashMap<String, String>()
        fun claim(target: Path, origin: String, what: String): Boolean {
            val owner = owners.putIfAbsent(target.toString().lowercase(Locale.ROOT), origin) ?: return true
            collisions += "$origin $what: not written, ${target.fileName} already comes from $owner"
            return false
        }
        for (source in sources) {
            // The same file listed twice is one source.
            if (!seen.add(source.dir.resolve(source.name).normalize())) continue
            when {
                MermaidFileDetector.isMermaidFile(source.name) -> {
                    val targets = options.formats.mapNotNull { f -> SyncWriter.targetFor(source.dir, source.name, f)?.let { f to it } }
                        .filter { (f, target) -> claim(target, source.name, f.label) }.toMap()
                    if (targets.isNotEmpty()) jobs += Job(source.text, source.name, targets)
                }
                // A copy this export wrote is output, not a source: exporting it again would nest copies.
                source.name.endsWith(".rendered.md") -> Unit
                isMarkdown(source.name) -> {
                    val blocks = MarkdownMermaidBlocks.find(source.text)
                    if (blocks.isEmpty()) continue
                    // Markdown copies link to SVG when it is exported (sharp at any size), PNG otherwise.
                    val imageFormat = if (ExportFormat.SVG in options.formats || options.formats.isEmpty()) ExportFormat.SVG else ExportFormat.PNG
                    val formats = if (options.markdownCopies) options.formats + imageFormat else options.formats
                    val own = HashSet<Path>()
                    for (block in blocks) {
                        val origin = "${source.name} (line ${block.line})"
                        val targets = formats.associateWith { source.dir.resolve(blockImageName(source.name, block.index, it)) }
                            .filter { (f, target) -> claim(target, origin, f.label) }
                        own += targets.values
                        if (targets.isNotEmpty()) jobs += Job(block.text, origin, targets)
                    }
                    val copyPath = source.dir.resolve(renderedMarkdownName(source.name))
                    if (options.markdownCopies && claim(copyPath, source.name, "copy")) {
                        copies[copyPath] = { images -> withImages(source.text, blocks, images) }
                        copyImages[copyPath] = own
                    }
                }
            }
        }
        return Plan(jobs.take(MAX_DIAGRAMS), copies, (jobs.size - MAX_DIAGRAMS).coerceAtLeast(0), collisions, copyImages)
    }

    /** Draws again only [files], exports of [source]: nothing it doesn't export yet is created. */
    fun planAgain(source: Source, files: Set<Path>): Plan {
        val all = plan(listOf(source), Options(ExportFormat.entries.toSet(), markdownCopies = false))
        return Plan(all.jobs.map { job -> job.copy(targets = job.targets.filterValues { it in files }) }.filter { it.targets.isNotEmpty() }, emptyMap())
    }

    /**
     * [markdown] with each block whose index is in [images] replaced by an image link; a block that failed to
     * export keeps its code. [images] maps a block index to the file name of its image.
     */
    fun withImages(markdown: String, blocks: List<MarkdownMermaidBlocks.Block>, images: Map<Int, String>): String {
        val out = StringBuilder(markdown)
        for (block in blocks.asReversed()) {
            val image = images[block.index] ?: continue
            val end = closingLineEnd(markdown, block)
            out.replace(block.fenceStart, end, "![Mermaid diagram ${block.index}](${encodeLink(image)})")
        }
        return out.toString()
    }

    /** End of the closing fence's line (without its line break), or the end of the text for an unclosed block. */
    private fun closingLineEnd(markdown: String, block: MarkdownMermaidBlocks.Block): Int {
        val afterContent = block.content.last + 1
        if (afterContent >= markdown.length) return markdown.length
        val lineEnd = markdown.indexOf('\n', afterContent).let { if (it < 0) markdown.length else it }
        return if (lineEnd > afterContent && markdown[lineEnd - 1] == '\r') lineEnd - 1 else lineEnd
    }

    /** A relative link that survives spaces and parentheses in the file name. */
    fun encodeLink(name: String): String = buildString {
        for (c in name) {
            when (c) {
                ' ' -> append("%20")
                '(' -> append("%28")
                ')' -> append("%29")
                '<', '>' -> append(if (c == '<') "%3C" else "%3E")
                else -> append(c)
            }
        }
    }

    /** [notWritten]: the failures that are of the disk, not of a diagram. */
    data class Summary(val written: Int, val unchanged: Int, val failures: List<String>, val cut: Int, val notWritten: List<String> = emptyList())

    /**
     * Runs [plan]: each job through [exporter] (one at a time, [timeoutSeconds] each), each result written with
     * [SyncWriter] (only when it changed), then the Markdown copies. [isCanceled] is checked between diagrams.
     */
    fun run(plan: Plan, exporter: DiagramExporter, timeoutSeconds: Long = 60, isCanceled: () -> Boolean = { false }, progress: (Int) -> Unit = {}): Summary {
        var written = 0
        var unchanged = 0
        val failures = ArrayList(plan.collisions)
        val notWritten = ArrayList<String>()
        val exported = HashMap<Path, Boolean>()
        for ((i, job) in plan.jobs.withIndex()) {
            if (isCanceled()) break
            progress(i)
            for ((format, target) in job.targets) {
                val result = try {
                    exporter.export(job.text, format).get(timeoutSeconds, TimeUnit.SECONDS)
                } catch (e: TimeoutException) {
                    ExportResult.Failed("didn't render within $timeoutSeconds s")
                } catch (e: ExecutionException) {
                    ExportResult.Failed(e.cause?.message ?: "render failed")
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return Summary(written, unchanged, failures + "export interrupted", plan.cut)
                }
                val bytes = when (result) {
                    is ExportResult.Svg -> ExportStamp.svgFile(result.markup, result.source)
                    is ExportResult.Png -> ExportStamp.pngFile(result.bytes, result.source)
                    is ExportResult.Failed -> {
                        failures += "${job.origin} ${format.label}: ${result.message}"
                        null
                    }
                }
                if (bytes == null || (format == ExportFormat.SVG && result !is ExportResult.Svg) || (format == ExportFormat.PNG && result !is ExportResult.Png)) {
                    if (bytes != null) failures += "${job.origin} ${format.label}: the renderer returned the wrong format"
                    exported[target] = false
                    continue
                }
                when (val w = SyncWriter.write(target, bytes)) {
                    is WriteResult.Written -> { written++; exported[target] = true }
                    is WriteResult.Unchanged -> { unchanged++; exported[target] = true }
                    is WriteResult.Failed -> {
                        failures += "${job.origin}: ${w.message}"
                        notWritten += w.message
                        exported[target] = false
                    }
                }
            }
        }
        if (!isCanceled()) {
            for ((copyPath, render) in plan.markdownCopies) {
                // Only blocks whose image exists now are replaced; the copy names images relative to itself.
                val dir = copyPath.parent
                val images = HashMap<Int, String>()
                val base = copyPath.fileName.toString().removeSuffix(".rendered.md")
                val own = plan.copyImages[copyPath]
                for ((path, ok) in exported) {
                    // An image with a block's name that another source wrote isn't that block's image.
                    if (!ok || path.parent != dir || (own != null && path !in own)) continue
                    val name = path.fileName.toString()
                    val match = Regex("^" + Regex.escape(base) + "-mermaid-(\\d+)\\.(svg|png)$").matchEntire(name) ?: continue
                    val index = match.groupValues[1].toInt()
                    // Prefer SVG when both exist.
                    if (images[index]?.endsWith(".svg") != true) images[index] = name
                }
                when (val w = SyncWriter.write(copyPath, render(images).toByteArray(Charsets.UTF_8))) {
                    is WriteResult.Written -> written++
                    is WriteResult.Unchanged -> unchanged++
                    is WriteResult.Failed -> failures += w.message
                }
            }
        }
        return Summary(written, unchanged, failures, plan.cut, notWritten)
    }
}
