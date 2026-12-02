package dev.gaphunter.mermaidcompanion.completion

import dev.gaphunter.mermaidcompanion.keywords.MermaidKeywords
import dev.gaphunter.mermaidcompanion.lang.MermaidLexer
import dev.gaphunter.mermaidcompanion.lang.MermaidRegions
import dev.gaphunter.mermaidcompanion.lang.MermaidTokenTypes

/**
 * What to offer at a caret position in a Mermaid diagram. Pure (text and offset in, candidates out), so
 * every context is unit-tested; [MermaidCompletionContributor] only turns the result into lookup items.
 *
 * Contexts, in the order they are recognized:
 * - in the front matter or a `%%{ }%%` directive: configuration keys, or the values of `theme`, `look` and
 *   `layout` right after their key;
 * - after `@{ ... shape:` on the same line: mermaid.js's node shapes;
 * - before the diagram's first word: the diagram types;
 * - inside a quoted string, a bracketed label or the free text after `:`: nothing (it's the author's text);
 * - anywhere else: the keywords of the diagram's type and the ids already used in the diagram.
 */
object MermaidCompletionModel {

    enum class Context { CONFIG_KEY, CONFIG_VALUE, SHAPE, DIAGRAM_TYPE, FREE_TEXT, BODY }

    data class Item(val text: String, val typeText: String)

    data class Result(val context: Context, val items: List<Item>)

    /** mermaid.js 12.4.1's node shapes (`A@{ shape: cyl }`), short name to description, from its own registry. */
    val SHAPES: Map<String, String> = linkedMapOf(
        "rect" to "Rectangle",
        "rounded" to "Rounded Rectangle",
        "stadium" to "Stadium",
        "fr-rect" to "Framed Rectangle",
        "cyl" to "Cylinder",
        "datastore" to "Data Store",
        "folder" to "Folder",
        "bucket" to "Bucket",
        "console" to "Console (terminal window)",
        "browser" to "Browser",
        "person" to "Person",
        "circle" to "Circle",
        "bang" to "Bang",
        "cloud" to "Cloud",
        "diam" to "Diamond",
        "hex" to "Hexagon",
        "lean-r" to "Lean Right",
        "lean-l" to "Lean Left",
        "trap-b" to "Trapezoid Base Bottom",
        "trap-t" to "Trapezoid Base Top",
        "dbl-circ" to "Double Circle",
        "text" to "Text Block",
        "notch-rect" to "Notched Rectangle",
        "lin-rect" to "Lined Rectangle",
        "sm-circ" to "Small Circle",
        "fr-circ" to "Framed Circle",
        "fork" to "Filled Rectangle",
        "hourglass" to "Hourglass",
        "brace" to "Curly Brace",
        "brace-r" to "Curly Brace",
        "braces" to "Curly Braces",
        "bolt" to "Lightning Bolt",
        "doc" to "Document",
        "delay" to "Half-Rounded Rectangle",
        "h-cyl" to "Horizontal Cylinder",
        "lin-cyl" to "Lined Cylinder",
        "curv-trap" to "Curved Trapezoid",
        "div-rect" to "Divided Rectangle",
        "tri" to "Triangle",
        "win-pane" to "Window Pane",
        "f-circ" to "Filled Circle",
        "notch-pent" to "Trapezoidal Pentagon",
        "flip-tri" to "Flipped Triangle",
        "sl-rect" to "Sloped Rectangle",
        "docs" to "Stacked Document",
        "st-rect" to "Stacked Rectangle",
        "bow-rect" to "Bow Tie Rectangle",
        "cross-circ" to "Crossed Circle",
        "tag-doc" to "Tagged Document",
        "tag-rect" to "Tagged Rectangle",
        "flag" to "Flag",
        "odd" to "Odd",
        "lin-doc" to "Lined Document",
    )

    /** Themes mermaid.js itself knows by name (the plugin's own presets are toolbar settings, not diagram config). */
    val THEMES = listOf("default", "neutral", "dark", "forest", "base", "neo", "neo-dark", "redux", "redux-dark", "redux-color", "redux-dark-color")
    val LOOKS = listOf("classic", "handDrawn", "neo")
    val LAYOUTS = listOf("dagre", "elk", "layered")
    val CONFIG_KEYS = listOf("title", "config", "theme", "look", "layout", "themeVariables", "fontFamily", "maxTextSize", "maxEdges")

    private val VALUE_KEY = Regex("""(?:^|[\s{,"'])(theme|look|layout)["']?\s*:\s*["']?[\w-]*$""")
    private val SHAPE_KEY = Regex("""@\{[^}]*\bshape\s*:\s*[\w-]*$""")

    fun suggest(text: String, offset: Int): Result {
        val caret = offset.coerceIn(0, text.length)
        val lineStart = text.lastIndexOf('\n', caret - 1) + 1
        val before = text.substring(lineStart, caret)

        if (inConfig(text, caret)) {
            VALUE_KEY.find(before)?.let { match ->
                val values = when (match.groupValues[1]) {
                    "theme" -> THEMES
                    "look" -> LOOKS
                    else -> LAYOUTS
                }
                return Result(Context.CONFIG_VALUE, values.map { Item(it, match.groupValues[1]) })
            }
            return Result(Context.CONFIG_KEY, CONFIG_KEYS.map { Item(it, "config") })
        }
        if (SHAPE_KEY.containsMatchIn(before)) {
            return Result(Context.SHAPE, SHAPES.map { (name, description) -> Item(name, description) })
        }

        val scan = scan(text, caret)
        if (scan.header == null) {
            return Result(Context.DIAGRAM_TYPE, MermaidKeywords.DIAGRAM_TYPES.keys.sorted().map { Item(it, "diagram type") })
        }
        if (scan.freeTextAtCaret) return Result(Context.FREE_TEXT, emptyList())

        val type = MermaidKeywords.DIAGRAM_TYPES[scan.header]
        val keywords = MermaidKeywords.keywordsFor(type)
        val items = LinkedHashMap<String, Item>()
        for (k in keywords.sorted()) items[k] = Item(k, "keyword")
        for (id in scan.ids) if (id !in items) items[id] = Item(id, "id")
        return Result(Context.BODY, items.values.toList())
    }

    /** True inside the front matter (also one still being typed, not yet closed) or a directive. */
    private fun inConfig(text: String, caret: Int): Boolean {
        val firstLineEnd = text.indexOf('\n').let { if (it < 0) text.length else it }
        if (text.substring(0, firstLineEnd).trim() == "---" && caret > firstLineEnd) {
            val closed = MermaidRegions.frontMatterEnd(text)
            if (closed == 0 || caret < closed) return true
        }
        // Between "%%{" and "}%%"; a directive still being typed (never closed) runs to the end of the file.
        return MermaidRegions.directives(text).any { range ->
            val closed = range.last >= range.first + 5 && text.startsWith("}%%", range.last - 2)
            caret >= range.first + 3 && (if (closed) caret <= range.last - 2 else true)
        }
    }

    private class Scan(val header: String?, val freeTextAtCaret: Boolean, val ids: Set<String>)

    private const val MAX_IDS = 500

    /**
     * One pass of the lexer outside configuration: the header, whether the caret sits in free text, and the
     * identifiers used as ids (outside labels, strings and the text after `:`), without the word at the caret.
     */
    private fun scan(text: String, caret: Int): Scan {
        val skip = MermaidRegions.skipped(text)
        val lexer = MermaidLexer()
        lexer.start(text, 0, text.length, 0)
        var header: String? = null
        var headerSeen = false
        var depth = 0
        var afterColon = false
        var inString = false
        var stateAtCaret: Boolean? = null // "free text" as it stands right before the first token at the caret
        val ids = LinkedHashSet<String>()
        while (lexer.tokenType != null) {
            val t = lexer.tokenType!!
            val start = lexer.tokenStart
            val end = lexer.tokenEnd
            if (stateAtCaret == null && start >= caret) stateAtCaret = depth > 0 || afterColon
            if (text.subSequence(start, end).contains('\n')) {
                depth = 0
                afterColon = false
            }
            val holdsCaret = start < caret && caret <= end
            when {
                t == MermaidTokenTypes.WHITESPACE || t == MermaidTokenTypes.COMMENT -> Unit
                skip(start) -> Unit
                t == MermaidTokenTypes.STRING -> if (start < caret && caret < end) inString = true
                t == MermaidTokenTypes.UNTERMINATED_STRING -> if (holdsCaret) inString = true
                t == MermaidTokenTypes.LBRACKET || t == MermaidTokenTypes.LPAREN || t == MermaidTokenTypes.LBRACE -> depth++
                t == MermaidTokenTypes.RBRACKET || t == MermaidTokenTypes.RPAREN || t == MermaidTokenTypes.RBRACE -> if (depth > 0) depth--
                t == MermaidTokenTypes.COLON -> if (headerSeen && depth == 0) afterColon = true
                t == MermaidTokenTypes.IDENTIFIER -> {
                    val word = text.substring(start, end)
                    when {
                        !headerSeen -> {
                            // The first word declares the type; only one that is complete before the caret counts.
                            headerSeen = true
                            if (end < caret || (end == caret && !holdsCaret)) header = word
                        }
                        holdsCaret -> Unit // the word being typed is not an id yet
                        depth == 0 && !afterColon && ids.size < MAX_IDS -> ids += word
                    }
                }
            }
            lexer.advance()
        }
        val freeText = inString || (stateAtCaret ?: (depth > 0 || afterColon))
        val type = header?.let { MermaidKeywords.DIAGRAM_TYPES[it] }
        val keywords = MermaidKeywords.keywordsFor(type)
        return Scan(header, freeText, ids.filterTo(LinkedHashSet()) { it !in keywords && it != header })
    }
}
