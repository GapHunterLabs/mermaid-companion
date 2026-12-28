package dev.gaphunter.mermaidcompanion.preview

import dev.gaphunter.mermaidcompanion.licensing.ProGate

/**
 * Whether the plugin acts on a message from the preview page. The toolbar actions check the license before they
 * ask the page for an export, and this checks it again when the export arrives, so SVG markup never reaches a file
 * or the clipboard without it, whatever asked the page for it. Export on Save's SVG needs no check here: its
 * coordinator takes only the export it asked for, and checks the license again when it arrives.
 */
object BridgeGate {
    fun allows(message: BridgeMessage): Boolean = when (message) {
        is BridgeMessage.Svg, is BridgeMessage.CopySvg -> ProGate.allowsSvgExport()
        else -> true
    }
}
