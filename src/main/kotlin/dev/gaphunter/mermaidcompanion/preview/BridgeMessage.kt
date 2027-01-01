package dev.gaphunter.mermaidcompanion.preview

import java.util.Base64

/**
 * One message from the preview page (companion-preview.js) to the plugin,
 * sent through a JBCefJSQuery as `kind:payload`. Parsed and validated here,
 * so nothing half-formed ever reaches the file system.
 */
sealed interface BridgeMessage {
    /** [source] is the text the page drew it from; null when the page didn't say. */
    data class Svg(val markup: String, val source: String? = null) : BridgeMessage
    class Png(val bytes: ByteArray, val source: String? = null) : BridgeMessage
    data class Failure(val message: String) : BridgeMessage
    data class Zoom(val percent: Int) : BridgeMessage

    /** A render, asked for or not, put a diagram on screen. Sent bare, as `shown`. */
    object Shown : BridgeMessage

    /** The render the plugin asked for (identified by [token]) finished. */
    data class Rendered(val token: Int) : BridgeMessage

    /** That render could not be drawn (a syntax error while typing, say). */
    data class RenderFailed(val token: Int, val message: String) : BridgeMessage

    /** A newer render replaced that one before it finished. */
    data class RenderSuperseded(val token: Int) : BridgeMessage

    /** Exports the plugin asked for itself (Export on Save): written without a file dialog. */
    data class SyncSvg(val markup: String, val source: String? = null) : BridgeMessage
    class SyncPng(val bytes: ByteArray, val source: String? = null) : BridgeMessage
    data class SyncFailure(val message: String) : BridgeMessage

    /** Exports for the clipboard: copied, never written to a file. */
    data class CopySvg(val markup: String) : BridgeMessage
    class CopyPng(val bytes: ByteArray) : BridgeMessage
    data class CopyFailure(val message: String) : BridgeMessage

    /** A click on a node, class, state, entity, subgraph or participant: move the caret to [name]. */
    data class GoToName(val name: String) : BridgeMessage

    /** A click on the [index]-th mindmap node (0 = the root). */
    data class GoToMindmapNode(val index: Int) : BridgeMessage

    companion object {
        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())

        /** Null for anything this plugin never sends. */
        fun parse(payload: String): BridgeMessage? {
            if (payload == "shown") return Shown
            val kind = payload.substringBefore(':', "")
            val body = payload.substringAfter(':', "")
            return when (kind) {
                "svg" -> withSource(body) { file, source ->
                    if (file.trimStart().startsWith("<svg")) Svg(file, source) else Failure("The exported SVG was empty or malformed.")
                }
                "png" -> withSource(body) { file, source ->
                    decodePng(file).let { if (it is Png) Png(it.bytes, source) else it }
                }
                "error" -> Failure(body.ifBlank { "Export failed." })
                "zoom" -> body.toIntOrNull()?.let { Zoom(it) }
                "rendered" -> body.toIntOrNull()?.let { Rendered(it) }
                "rendersuperseded" -> body.toIntOrNull()?.let { RenderSuperseded(it) }
                "renderfailed" -> body.substringBefore(':', "").toIntOrNull()?.let { token ->
                    RenderFailed(token, body.substringAfter(':', "").ifBlank { "The diagram doesn't render." })
                }
                "syncsvg" -> withSource(body) { file, source ->
                    if (file.trimStart().startsWith("<svg")) SyncSvg(file, source) else SyncFailure("The exported SVG was empty or malformed.")
                }
                "syncpng" -> withSource(body) { file, source ->
                    when (val decoded = decodePng(file)) {
                        is Png -> SyncPng(decoded.bytes, source)
                        is Failure -> SyncFailure(decoded.message)
                        else -> null
                    }
                }
                "syncerror" -> SyncFailure(body.ifBlank { "Export failed." })
                "copysvg" -> if (body.trimStart().startsWith("<svg")) CopySvg(body) else CopyFailure("The copied SVG was empty or malformed.")
                "copypng" -> when (val decoded = decodePng(body)) {
                    is Png -> CopyPng(decoded.bytes)
                    is Failure -> CopyFailure(decoded.message)
                    else -> null
                }
                "copyerror" -> CopyFailure(body.ifBlank { "Copy failed." })
                "goto" -> parseGoTo(body)
                else -> null
            }
        }

        private val SOURCE_LENGTH = Regex("""^@(\d{1,9})@""")

        /** Splits `@<length>@<source><file>`. A length that doesn't fit leaves the body whole, which then isn't a file. */
        private inline fun withSource(body: String, parse: (String, String?) -> BridgeMessage?): BridgeMessage? {
            val head = SOURCE_LENGTH.find(body) ?: return parse(body, null)
            val start = head.range.last + 1
            val length = head.groupValues[1].toInt()
            if (length > body.length - start) return parse(body, null)
            return parse(body.substring(start + length), body.substring(start, start + length))
        }

        const val MAX_NAME_LENGTH = 256
        const val MAX_MINDMAP_INDEX = 100_000

        /** `name:<id>` or `index:<n>`; anything else, an empty or overlong name, or a control character is dropped. */
        private fun parseGoTo(body: String): BridgeMessage? {
            val kind = body.substringBefore(':', "")
            val value = body.substringAfter(':', "")
            return when (kind) {
                "name" -> value.takeIf { it.isNotEmpty() && it.length <= MAX_NAME_LENGTH && it.none { c -> c.isISOControl() } }
                    ?.let { GoToName(it) }
                "index" -> value.takeIf { it.length <= 6 && it.all { c -> c in '0'..'9' } && it.isNotEmpty() }
                    ?.toInt()?.takeIf { it <= MAX_MINDMAP_INDEX }?.let { GoToMindmapNode(it) }
                else -> null
            }
        }

        private fun decodePng(base64: String): BridgeMessage {
            val bytes = try {
                Base64.getDecoder().decode(base64)
            } catch (e: IllegalArgumentException) {
                return Failure("The exported PNG was not valid base64.")
            }
            val isPng = bytes.size > PNG_SIGNATURE.size && PNG_SIGNATURE.indices.all { bytes[it] == PNG_SIGNATURE[it] }
            return if (isPng) Png(bytes) else Failure("The exported PNG was empty or malformed.")
        }
    }
}
