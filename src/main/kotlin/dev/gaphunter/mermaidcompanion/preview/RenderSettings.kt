package dev.gaphunter.mermaidcompanion.preview

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VirtualFile
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import java.io.IOException
import java.io.StringReader

/**
 * Pro: how mermaid.js lays a diagram out. Dagre is the layout diagrams always had and stays the default (and the
 * only one without a license); ELK and Layered come with mermaid.js 12. A layout set in the diagram's own front
 * matter wins. Remembered IDE-wide; the ids are the ones `companion-preview.js` accepts.
 */
enum class DiagramLayout(val id: String, val displayName: String) {
    DAGRE("dagre", "Dagre (default)"),
    ELK("elk", "ELK"),
    LAYERED("layered", "Layered");

    companion object {
        private const val KEY = "dev.gaphunter.mermaidcompanion.diagramLayout"

        fun fromId(id: String?): DiagramLayout = entries.firstOrNull { it.id == id } ?: DAGRE

        var current: DiagramLayout
            get() = fromId(PropertiesComponent.getInstance().getValue(KEY))
            set(value) = PropertiesComponent.getInstance().setValue(KEY, value.id, DAGRE.id)

        fun effective(): DiagramLayout = if (ProGate.isOpen()) current else DAGRE
    }
}

/**
 * Pro: mermaid.js's size limits. Without a license, or with a stored value outside the accepted range, mermaid's
 * own defaults apply. The ranges are the same `companion-preview.js` enforces (checked by RenderSettingsTest), so a
 * value the settings dialog accepts is never silently replaced in the page.
 */
data class RenderLimits(val maxTextSize: Int, val maxEdges: Int) {
    fun toJs(): String = "{ maxTextSize: $maxTextSize, maxEdges: $maxEdges }"

    companion object {
        val TEXT_RANGE = 1_000..1_000_000
        val EDGES_RANGE = 50..5_000
        val DEFAULT = RenderLimits(50_000, 500)

        private const val TEXT_KEY = "dev.gaphunter.mermaidcompanion.maxTextSize"
        private const val EDGES_KEY = "dev.gaphunter.mermaidcompanion.maxEdges"

        /** Why [value] can't be the limit [name], or null when it can. Names the limit and its range. */
        fun problem(name: String, value: String, range: IntRange): String? {
            val n = value.trim().takeIf { it.matches(Regex("\\d{1,9}")) }?.toInt()
            return if (n == null || n !in range) "$name must be a whole number from ${range.first} to ${range.last}" else null
        }

        var current: RenderLimits
            get() {
                val p = PropertiesComponent.getInstance()
                val text = p.getInt(TEXT_KEY, DEFAULT.maxTextSize).takeIf { it in TEXT_RANGE } ?: DEFAULT.maxTextSize
                val edges = p.getInt(EDGES_KEY, DEFAULT.maxEdges).takeIf { it in EDGES_RANGE } ?: DEFAULT.maxEdges
                return RenderLimits(text, edges)
            }
            set(value) {
                require(value.maxTextSize in TEXT_RANGE) { "maxTextSize must be from ${TEXT_RANGE.first} to ${TEXT_RANGE.last}" }
                require(value.maxEdges in EDGES_RANGE) { "maxEdges must be from ${EDGES_RANGE.first} to ${EDGES_RANGE.last}" }
                val p = PropertiesComponent.getInstance()
                p.setValue(TEXT_KEY, value.maxTextSize, DEFAULT.maxTextSize)
                p.setValue(EDGES_KEY, value.maxEdges, DEFAULT.maxEdges)
            }

        fun effective(): RenderLimits = if (ProGate.isOpen()) current else DEFAULT
    }
}

/**
 * Pro: a theme shared by the project, in `.mermaid-theme.json` at the project root:
 * `{ "extends": "blueprint", "themeVariables": { "primaryColor": "#0b3d91", "fontFamily": "Inter" } }`.
 * Read here only to report clear problems; `companion-preview.js` applies it and drops anything unsafe again.
 */
object ProjectTheme {
    const val FILE_NAME = ".mermaid-theme.json"
    const val MAX_BYTES = 64 * 1024

    /** What "Project Theme..." writes when the project has none: a valid theme to edit, not an empty file. */
    val STARTER = """
        {
          "extends": "high-contrast",
          "themeVariables": {
            "primaryColor": "#e8f0fe",
            "primaryBorderColor": "#1a73e8",
            "lineColor": "#1a73e8",
            "fontFamily": "Arial, sans-serif"
          }
        }
    """.trimIndent() + "\n"
    val PRESETS = setOf("high-contrast", "blueprint", "monochrome")
    private val NAME = Regex("^[A-Za-z][A-Za-z0-9]{0,63}$")

    /** [json] is what the page gets (null: no project theme); [problem] says why the file is ignored or partly ignored. */
    data class Loaded(val json: String?, val problem: String?)

    fun find(project: Project): VirtualFile? = project.guessProjectDir()?.findChild(FILE_NAME)?.takeIf { !it.isDirectory }

    fun load(file: VirtualFile?): Loaded {
        if (file == null) return Loaded(null, null)
        if (file.length > MAX_BYTES) return Loaded(null, "$FILE_NAME is larger than ${MAX_BYTES / 1024} KB and is ignored")
        return parse(String(file.contentsToByteArray(), Charsets.UTF_8))
    }

    /** Never repeats the file's content in a message: only names the part that is wrong. */
    fun parse(text: String): Loaded {
        // The page reads it with JSON.parse, which rejects a byte order mark: it is dropped here, for both.
        val clean = text.removePrefix("\uFEFF")
        // Strict reading, like the page's JSON.parse: no unquoted names, comments or trailing data. Gson's
        // JsonParser.parseString is lenient and would accept text the page then ignores.
        val root = readStrict(clean) ?: return Loaded(null, "$FILE_NAME is not valid JSON and is ignored")
        if (!root.isJsonObject) return Loaded(null, "$FILE_NAME must be a JSON object and is ignored")
        val obj = root.asJsonObject
        val vars = obj.get("themeVariables")
        // A file that only says which exports the project wants (see ExportProfile) is not a broken theme.
        if (vars == null && obj.has("exports") && !obj.has("extends")) return Loaded(null, null)
        if (vars == null || !vars.isJsonObject) return Loaded(null, "$FILE_NAME has no \"themeVariables\" object and is ignored")
        val extends = obj.get("extends")
        val extendsProblem = when {
            extends == null -> null
            !extends.isJsonPrimitive || !extends.asJsonPrimitive.isString || extends.asString !in PRESETS ->
                "\"extends\" must be one of ${PRESETS.sorted().joinToString(", ")}; the theme starts from mermaid's base theme"
            else -> null
        }
        val entries = vars.asJsonObject.entrySet()
        val usable = entries.count { (key, value) -> NAME.matches(key) && usableValue(value) }
        if (usable == 0) return Loaded(null, "$FILE_NAME has no usable theme variable and is ignored")
        val dropped = entries.size - usable
        val droppedProblem = if (dropped > 0) "$dropped theme variable(s) in $FILE_NAME are ignored: a name must be letters and digits, a value a short color, size, font or true/false" else null
        return Loaded(clean, listOfNotNull(extendsProblem, droppedProblem).joinToString("; ").ifEmpty { null })
    }

    /** [text] as one JSON value, or null when it isn't exactly that. */
    internal fun readStrict(text: String): JsonElement? = try {
        val reader = JsonReader(StringReader(text.removePrefix("\uFEFF")))
        Gson().getAdapter(JsonElement::class.java).read(reader)?.takeIf { reader.peek() == JsonToken.END_DOCUMENT }
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) { // JsonParseException, IllegalStateException, NumberFormatException
        null
    }

    private fun usableValue(value: JsonElement): Boolean {
        if (!value.isJsonPrimitive) return false
        val p = value.asJsonPrimitive
        return when {
            p.isBoolean -> true
            p.isNumber -> p.asDouble.isFinite()
            p.isString -> p.asString.length <= 200 && p.asString.none { it in "<>{};" }
            else -> false
        }
    }

    /** The JSON the page applies, or null without a license or a usable file. */
    fun effective(project: Project): Loaded = if (ProGate.isOpen()) load(find(project)) else Loaded(null, null)
}
