package dev.gaphunter.mermaidcompanion.markdown

/**
 * The ```mermaid (or ~~~mermaid) fenced blocks of a Markdown text, read the way CommonMark reads fences:
 * an opening fence of three or more backticks or tildes, indented at most three spaces; an info string whose
 * first word is `mermaid` (any case); and a closing fence of the same character, at least as long, with nothing
 * after it but spaces. A block never closed runs to the end of the text. A backtick fence's info string can't
 * contain a backtick. Pure, so it is used by the "Open in Preview" action, batch export and their tests alike.
 */
object MarkdownMermaidBlocks {

    /** [content] is the diagram text (without the fences); [index] counts Mermaid blocks from 1; [line] is the opening fence's line, from 1. */
    data class Block(val index: Int, val line: Int, val fenceStart: Int, val content: IntRange, val text: String)

    private val OPENING = Regex("""^( {0,3})(`{3,}|~{3,})[ \t]*([^\r\n]*)$""")

    fun isMermaidInfo(info: String): Boolean = info.trim().split(Regex("""[\s{]""")).firstOrNull().equals("mermaid", ignoreCase = true)

    fun find(markdown: String): List<Block> {
        val out = ArrayList<Block>()
        val lines = lineStarts(markdown)
        var i = 0
        while (i < lines.size) {
            val (start, end) = lines[i]
            val match = OPENING.matchEntire(markdown.substring(start, end))
            if (match == null) {
                i++
                continue
            }
            val fence = match.groupValues[2]
            val info = match.groupValues[3]
            if (fence[0] == '`' && info.contains('`')) { // not a fence at all (an inline code span)
                i++
                continue
            }
            // Find the closing fence.
            var j = i + 1
            while (j < lines.size && !isClosing(markdown.substring(lines[j].first, lines[j].second), fence)) j++
            if (isMermaidInfo(info)) {
                val contentStart = if (i + 1 < lines.size) lines[i + 1].first else markdown.length
                val contentEnd = when {
                    j < lines.size -> lines[j].first
                    else -> markdown.length
                }.coerceAtLeast(contentStart)
                out += Block(out.size + 1, i + 1, start, contentStart until contentEnd, markdown.substring(contentStart, contentEnd))
            }
            i = j + 1
        }
        return out
    }

    /** The Mermaid block whose fences or content contain [offset], or null. */
    fun blockAt(markdown: String, offset: Int): Block? =
        find(markdown).firstOrNull { offset >= it.fenceStart && offset <= closingEnd(markdown, it) }

    private fun closingEnd(markdown: String, block: Block): Int {
        val afterContent = block.content.last + 1
        if (afterContent >= markdown.length) return markdown.length
        val lineEnd = markdown.indexOf('\n', afterContent).let { if (it < 0) markdown.length else it }
        return lineEnd
    }

    private fun isClosing(line: String, fence: String): Boolean {
        val trimmedEnd = line.trimEnd(' ', '\t', '\r')
        val indent = trimmedEnd.length - trimmedEnd.trimStart(' ').length
        if (indent > 3) return false
        val body = trimmedEnd.substring(indent)
        return body.length >= fence.length && body.all { it == fence[0] }
    }

    /** [start, end) of every line, without its line break. */
    private fun lineStarts(text: String): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var start = 0
        while (start <= text.length) {
            val nl = text.indexOf('\n', start)
            if (nl < 0) {
                if (start < text.length) out += start to text.length
                break
            }
            val end = if (nl > start && text[nl - 1] == '\r') nl - 1 else nl
            out += start to end
            start = nl + 1
        }
        return out
    }
}
