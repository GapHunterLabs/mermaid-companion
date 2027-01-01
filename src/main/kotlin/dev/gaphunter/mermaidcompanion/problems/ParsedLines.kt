package dev.gaphunter.mermaidcompanion.problems

/**
 * The line of a diagram that an error of mermaid.js is about. mermaid.js doesn't count the lines of the text it gets:
 * it first takes out the front matter, the `%%{...}%%` directives and, for almost every type, the comments and the blank
 * lines before them. This takes out the same things while remembering where each character came from.
 */
object ParsedLines {

    private val NUMBER = Regex("""\b(?:on|at) line (\d{1,9})\b""")
    private val DIRECTIVE = Regex("""%{2}\{\s*\w[\s\S]*?\}%{2}""")
    private val COMMENTS = Regex("""^\s*%%(?!\{)[^\n]+\n?""", RegexOption.MULTILINE)
    private val KEEPS_COMMENTS = Regex("""^\s*(?:agentflow|eventmodeling)\b""")
    private val SANKEY = Regex("""^\s*sankey\b""")
    private val EMPTY_LINES = Regex("""(?<=\n)\n+""")

    /** The line of [diagram], from 1, that [message] names; null when it names none the diagram has. */
    fun of(message: String, diagram: String): Int? {
        val parsed = NUMBER.find(message)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return toSource(parsed, diagram)
    }

    /** Line [parsed] of what mermaid.js read, as a line of [diagram]; both from 1. */
    fun toSource(parsed: Int, diagram: String): Int? {
        if (parsed < 1) return null
        var text = Tracked(diagram, IntArray(diagram.length) { it })
        text = text.drop(0 until frontMatterEnd(diagram))
        text = text.without(DIRECTIVE)
        val bare = text.without(COMMENTS).trimStart()
        // Measured for the 32 types (DiagramCheckBrowserTest): two are parsed with their comments, one without empty lines.
        if (!KEEPS_COMMENTS.containsMatchIn(bare.text)) text = bare
        if (SANKEY.containsMatchIn(bare.text)) text = text.without(EMPTY_LINES)
        var offset = 0
        repeat(parsed - 1) {
            val end = text.text.indexOf('\n', offset)
            // The parser adds a line break at the end and may point past it: that is the last line.
            if (end < 0) return if (it == parsed - 2) lineAt(diagram, diagram.trimEnd().length) else null
            offset = end + 1
        }
        val at = if (offset < text.origin.size) text.origin[offset] else diagram.trimEnd().length
        return lineAt(diagram, at)
    }

    private fun lineAt(text: String, offset: Int): Int = text.substring(0, offset.coerceAtMost(text.length)).count { it == '\n' } + 1

    /** Just past the line that closes a `---` front matter, or 0 when there is none. */
    private fun frontMatterEnd(text: String): Int {
        val first = text.indexOf('\n')
        if (first < 0 || text.substring(0, first).trim() != "---") return 0
        var start = first + 1
        while (start < text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            if (text.substring(start, end).trim() == "---") return (end + 1).coerceAtMost(text.length)
            start = end + 1
        }
        return 0
    }

    private class Tracked(val text: String, val origin: IntArray) {
        fun drop(range: IntRange): Tracked =
            if (range.isEmpty()) this else Tracked(text.removeRange(range), origin.filterIndexed { i, _ -> i !in range }.toIntArray())

        fun without(regex: Regex): Tracked {
            val keep = BooleanArray(text.length) { true }
            for (match in regex.findAll(text)) for (i in match.range) keep[i] = false
            val kept = text.indices.filter { keep[it] }
            return Tracked(String(CharArray(kept.size) { text[kept[it]] }), IntArray(kept.size) { origin[kept[it]] })
        }

        fun trimStart(): Tracked = drop(0 until text.length - text.trimStart().length)
    }
}
