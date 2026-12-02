package dev.gaphunter.mermaidcompanion.compare

import com.google.gson.JsonObject
import dev.gaphunter.mermaidcompanion.keywords.MermaidKeywordScanner

/**
 * What changed between two versions of a diagram, by node: a name only in the newer version was added, only in the
 * older one removed, and in both but on different lines (another label, shape, edge or style) changed. Names are
 * found like rename finds them, so a word inside a label is never taken for a node. Pure.
 */
object DiagramDiff {

    data class Result(val added: Set<String>, val removed: Set<String>, val changed: Set<String>) {
        val isEmpty: Boolean get() = added.isEmpty() && removed.isEmpty() && changed.isEmpty()
    }

    fun compare(before: String, after: String): Result {
        val old = linesById(before)
        val new = linesById(after)
        return Result(
            added = (new.keys - old.keys).toSortedSet(),
            removed = (old.keys - new.keys).toSortedSet(),
            changed = old.keys.intersect(new.keys).filterTo(sortedSetOf()) { old[it] != new[it] },
        )
    }

    /**
     * What a node is, for comparing: its own declarations (the shape and label right after its name, `a[Start]`),
     * its edges (the other end and the arrow, both directions) and the other statements that name it (`style a ...`,
     * `class a hot`, `click a ...`). Whitespace is collapsed and order doesn't matter, so reformatting or moving
     * lines changes nothing, and a label change on `a` in `a[Start] --> b` changes `a` only.
     */
    private fun linesById(text: String): Map<String, List<String>> {
        val out = HashMap<String, MutableList<String>>()
        val ids = MermaidKeywordScanner.scan(text).ids.entries.sortedBy { it.key }
        val byLine = ids.groupBy { text.lastIndexOf('\n', it.key - 1) + 1 }
        for ((lineStart, onLine) in byLine) {
            val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
            var edge = false
            for (k in 0 until onLine.size - 1) {
                val (aStart, a) = onLine[k]
                val (bStart, b) = onLine[k + 1]
                val between = text.substring(aStart + a.length, bStart)
                val arrow = ARROW.find(stripShapes(between))?.value ?: continue
                edge = true
                out.getOrPut(a) { ArrayList() } += "to $b $arrow"
                out.getOrPut(b) { ArrayList() } += "from $a $arrow"
            }
            for ((start, name) in onLine) {
                val shape = shapeAfter(text, start + name.length, lineEnd)
                if (shape != null) out.getOrPut(name) { ArrayList() } += "is $shape"
                else out.getOrPut(name) { ArrayList() }
            }
            if (!edge) {
                val line = text.substring(lineStart, lineEnd).trim().replace(Regex("\\s+"), " ")
                for ((_, name) in onLine) out.getValue(name) += "in $line"
            }
        }
        return out.mapValues { (_, parts) -> parts.map { it.replace(Regex("\\s+"), " ") }.distinct().sorted() }
    }

    private val ARROW = Regex("""[<ox]?[-=.]{2,}[>ox)]*|[-=]+>>?|--[x)]|<<?[-=]+""")

    /** The bracketed shape right after a name (`[Start]`, `((x))`, `@{ shape: cyl }`), or null. */
    private fun shapeAfter(text: String, from: Int, lineEnd: Int): String? {
        var i = from
        if (i < lineEnd && text[i] == '@') i++
        if (i >= lineEnd || text[i] !in "[({>") return null
        val open = text[i]
        val close = when (open) { '[' -> ']'; '(' -> ')'; '{' -> '}'; else -> ']' }
        var depth = 0
        var j = i
        var quoted = false
        while (j < lineEnd) {
            val c = text[j]
            if (c == '"') quoted = !quoted
            if (!quoted) {
                if (c == open) depth++
                if (c == close) {
                    depth--
                    if (depth == 0) return text.substring(from, j + 1)
                }
            }
            j++
        }
        return text.substring(from, lineEnd)
    }

    /** The text between two names without the first name's shape, so a label never reads as an arrow. */
    private fun stripShapes(between: String): String = between.replace(Regex("""^@?(\[[^\]]*]|\([^)]*\)|\{[^}]*})+"""), "")

    /** Marks for the older version: removed and changed nodes. */
    fun beforeMarks(r: Result): String = json(r.removed.associateWith { "removed" } + r.changed.associateWith { "changed" })

    /** Marks for the newer version: added and changed nodes. */
    fun afterMarks(r: Result): String = json(r.added.associateWith { "added" } + r.changed.associateWith { "changed" })

    private fun json(marks: Map<String, String>): String = JsonObject().apply { marks.forEach { (k, v) -> addProperty(k, v) } }.toString()

    fun summary(r: Result): String =
        if (r.isEmpty) "No node was added, removed or changed" else "${r.added.size} added, ${r.removed.size} removed, ${r.changed.size} changed"
}
