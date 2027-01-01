package dev.gaphunter.mermaidcompanion.sync

import com.google.gson.JsonElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import dev.gaphunter.mermaidcompanion.detection.MermaidFileDetector
import dev.gaphunter.mermaidcompanion.licensing.ProGate
import dev.gaphunter.mermaidcompanion.preview.ProjectTheme
import java.io.IOException

/**
 * Pro: the exports a project wants for its diagrams, shared by everyone who works on it, in `.mermaid-theme.json`:
 * `"exports": { "formats": ["svg"], "folders": ["docs"] }`. Every `.mmd` and `.mermaid` file in those folders (the
 * whole project without them) is exported on save in those formats, and the export check for CI asks for them. The
 * rules are the same in `check_mermaid_exports.py` (compared by ExportCheckScriptTest).
 */
data class ExportProfile(val formats: Set<ExportFormat>, val folders: List<String>) {

    /** [path] is relative to the project, with `/`. */
    fun covers(path: String): Boolean = folders.any { it == "." || path.startsWith("$it/") }

    /** [problem] says why the project's wish is ignored; neither when the file doesn't mention exports. */
    data class Loaded(val profile: ExportProfile?, val problem: String?)

    companion object {
        private const val NAME = ProjectTheme.FILE_NAME
        private val NOTHING = Loaded(null, null)
        private val READ = Key.create<Pair<Long, Loaded>>("dev.gaphunter.mermaidcompanion.exportProfile")

        /** A file that isn't JSON at all is reported by [ProjectTheme], not twice. */
        fun parse(text: String): Loaded {
            val root = ProjectTheme.readStrict(text)?.takeIf { it.isJsonObject }?.asJsonObject ?: return NOTHING
            val element = root.get("exports") ?: return NOTHING
            if (!element.isJsonObject) return ignored("\"exports\" in $NAME must be an object")
            val exports = element.asJsonObject
            if (!setOf("formats", "folders").containsAll(exports.keySet())) return ignored("\"exports\" in $NAME can only have \"formats\" and \"folders\"")
            val names = strings(exports.get("formats"))
            val formats = ExportFormat.entries.filterTo(linkedSetOf()) { it.extension in names.orEmpty() }
            if (names == null || formats.size != names.toSet().size) return ignored("\"formats\" in $NAME must be a list with \"svg\", \"png\" or both")
            val folders = if (exports.has("folders")) strings(exports.get("folders")) else listOf(".")
            if (folders == null || !folders.all(::isInside)) return ignored("\"folders\" in $NAME must be a list of folders inside the project, written with /")
            return Loaded(ExportProfile(formats, folders.map { it.trimEnd('/') }), null)
        }

        private fun ignored(why: String) = Loaded(null, "$why; no export is made on its account")

        /** The strings of a list with at least one, or null. */
        private fun strings(element: JsonElement?): List<String>? {
            if (element == null || !element.isJsonArray || element.asJsonArray.isEmpty) return null
            return element.asJsonArray.map { item ->
                item.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
            }
        }

        private fun isInside(folder: String): Boolean =
            folder == "." || ('\\' !in folder && ':' !in folder && folder.trimEnd('/').split('/').none { it.isEmpty() || it == "." || it == ".." })

        /** Read again only when the file changes. */
        fun load(project: Project): Loaded {
            val file = ProjectTheme.find(project) ?: return NOTHING
            val stamp = file.modificationStamp
            file.getUserData(READ)?.let { (at, loaded) -> if (at == stamp) return loaded }
            if (file.length > ProjectTheme.MAX_BYTES) return NOTHING // ProjectTheme says so
            val loaded = try {
                parse(String(file.contentsToByteArray(), Charsets.UTF_8))
            } catch (e: IOException) {
                return NOTHING
            }
            file.putUserData(READ, stamp to loaded)
            return loaded
        }

        /** The formats the project wants for [file]; none without a license. */
        fun formatsFor(project: Project, file: VirtualFile): Set<ExportFormat> {
            if (!MermaidFileDetector.isMermaidFile(file.name) || !ProGate.isOpen()) return emptySet()
            val profile = load(project).profile ?: return emptySet()
            val path = project.guessProjectDir()?.let { VfsUtilCore.getRelativePath(file, it) } ?: return emptySet()
            return if (profile.covers(path)) profile.formats else emptySet()
        }
    }
}
