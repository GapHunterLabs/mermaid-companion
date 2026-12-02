package dev.gaphunter.mermaidcompanion.structure

import dev.gaphunter.mermaidcompanion.keywords.MermaidKeywordScanner
import dev.gaphunter.mermaidcompanion.keywords.MermaidKeywords

/**
 * The names a diagram declares and uses (node ids, participants, classes, states, entities...), as the keyword
 * scanner finds them: never inside a label, a string, an edge label or the free text after `:`. Pure; the
 * structure view, usage highlighting and rename are thin wrappers around it.
 */
object MermaidIds {

    enum class Kind { SUBGRAPH, ID }

    data class Node(val name: String, val offset: Int, val kind: Kind, val children: List<Node> = emptyList())

    /** The id whose word contains [offset] (or ends right at it), as (start offset, word); null elsewhere. */
    fun idAt(text: String, offset: Int): Pair<Int, String>? =
        MermaidKeywordScanner.scan(text).ids.entries.firstOrNull { (start, word) -> offset in start..start + word.length }
            ?.let { it.key to it.value }

    /** Start offsets of every use of [word] as an id, in order. */
    fun occurrences(text: String, word: String): List<Int> =
        MermaidKeywordScanner.scan(text).ids.filterValues { it == word }.keys.sorted()

    private val NAME = Regex("""^[\p{L}\p{N}_]+(-[\p{L}\p{N}_]+)*$""")

    /** Why [newName] can't replace [oldName] in [text], or null when it can. */
    fun renameProblem(text: String, oldName: String, newName: String): String? {
        val scan = MermaidKeywordScanner.scan(text)
        return when {
            newName == oldName -> "The name is unchanged"
            !NAME.matches(newName) -> "An id is letters, digits and _, with single hyphens between them"
            newName.length > 200 -> "The name is too long"
            MermaidKeywords.isKeyword(newName, scan.type) -> "'$newName' is a keyword in this diagram"
            newName in MermaidKeywords.DIAGRAM_TYPES -> "'$newName' is a diagram type"
            newName in scan.ids.values -> "'$newName' is already used in this diagram: renaming would merge the two"
            else -> null
        }
    }

    /** [text] with every use of [oldName] as an id replaced by [newName]; labels and free text are untouched. */
    fun rename(text: String, oldName: String, newName: String): String {
        renameProblem(text, oldName, newName)?.let { throw IllegalArgumentException(it) }
        val offsets = occurrences(text, oldName)
        val out = StringBuilder(text)
        for (start in offsets.asReversed()) out.replace(start, start + oldName.length, newName)
        return out.toString()
    }

    /**
     * The outline: each id once, at its first use, in order; inside a flowchart or swimlane `subgraph ... end`,
     * the ids first used there are its children. A subgraph is named by the id that follows `subgraph` on its line.
     */
    fun outline(text: String): List<Node> {
        val scan = MermaidKeywordScanner.scan(text)
        val nests = scan.type == "flowchart" || scan.type == "swimlane"
        data class Event(val offset: Int, val word: String, val keyword: Boolean)
        val events = ArrayList<Event>()
        for ((offset, kind) in scan.marks) if (kind == MermaidKeywordScanner.Kind.KEYWORD) events += Event(offset, text.wordAt(offset), true)
        for ((offset, word) in scan.ids) events += Event(offset, word, false)
        events.sortBy { it.offset }

        class Open(val offset: Int, var name: String?, val children: MutableList<Node> = ArrayList())
        val root = ArrayList<Node>()
        val stack = ArrayList<Open>()
        val seen = HashSet<String>()
        fun container(): MutableList<Node> = stack.lastOrNull()?.children ?: root
        for (e in events) {
            when {
                nests && e.keyword && e.word == "subgraph" -> stack += Open(e.offset, null)
                nests && e.keyword && e.word == "end" && stack.isNotEmpty() -> {
                    val open = stack.removeAt(stack.size - 1)
                    container() += Node(open.name ?: "subgraph", open.offset, Kind.SUBGRAPH, open.children)
                }
                e.keyword -> Unit
                stack.isNotEmpty() && stack.last().name == null && !text.hasNewlineBetween(stack.last().offset, e.offset) -> {
                    stack.last().name = e.word
                    seen += e.word
                }
                e.word !in seen -> {
                    seen += e.word
                    container() += Node(e.word, e.offset, Kind.ID)
                }
            }
        }
        // A subgraph never closed still shows, with what it holds.
        while (stack.isNotEmpty()) {
            val open = stack.removeAt(stack.size - 1)
            container() += Node(open.name ?: "subgraph", open.offset, Kind.SUBGRAPH, open.children)
        }
        return root
    }

    private fun String.wordAt(offset: Int): String {
        var end = offset
        while (end < length && (this[end].isLetterOrDigit() || this[end] == '_' || this[end] == '-')) end++
        return substring(offset, end)
    }

    private fun String.hasNewlineBetween(from: Int, to: Int): Boolean = indexOf('\n', from).let { it in from until to }
}
