package dev.gaphunter.mermaidcompanion.sync

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * Says inside an export which diagram text it was drawn from, so that an export left behind by its source can be
 * told without drawing anything: `data-mermaid-source="sha256-..."` on the root of an SVG, and a `tEXt` chunk named
 * `mermaid-source` in a PNG. It is a fingerprint, never the text, so an export doesn't carry the comments of its
 * source.
 *
 * What an editor or Git changes without changing the diagram doesn't count: a byte order mark, the kind of line
 * break, spaces and tabs at the end of a line, and empty lines at the end of the file.
 */
object ExportStamp {
    const val SVG_ATTRIBUTE = "data-mermaid-source"
    const val PNG_KEYWORD = "mermaid-source"

    private const val PREFIX = "sha256-"
    private val VALUE = Regex("""sha256-[0-9a-f]{64}""")
    private val BYTE_ORDER_MARK = 0xFEFF.toChar()
    private val LINE_BREAK = Regex("\r\n|\r|\n")

    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** Signature, then the IHDR chunk, which always comes first and always has 13 bytes of data. */
    private const val AFTER_IHDR = 8 + 12 + 13

    /** The bytes of an exported SVG: the same for every export of a diagram, with the fingerprint of [source]. */
    fun svgFile(markup: String, source: String?): ByteArray {
        val stable = SvgNormalizer.normalize(markup)
        return (if (source == null) stable else stampSvg(stable, source)).toByteArray(Charsets.UTF_8)
    }

    fun pngFile(png: ByteArray, source: String?): ByteArray = if (source == null) png else stampPng(png, source)

    fun of(source: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(normalize(source).toByteArray(Charsets.UTF_8))
        return PREFIX + digest.joinToString("") { "%02x".format(it) }
    }

    internal fun normalize(source: String): String =
        source.trimStart(BYTE_ORDER_MARK).split(LINE_BREAK).joinToString("\n") { it.trimEnd(' ', '\t') }.trimEnd('\n')

    /** [svg] with the fingerprint of [source] on its root, in place of one it already has. Not an SVG: unchanged. */
    fun stampSvg(svg: String, source: String): String {
        val root = root(svg) ?: return svg
        val out = StringBuilder(svg)
        root.attributes.filter { it.name == SVG_ATTRIBUTE }.asReversed().forEach { out.delete(it.start, it.end) }
        return out.insert(root.nameEnd, " $SVG_ATTRIBUTE=\"${of(source)}\"").toString()
    }

    /** The fingerprint an SVG carries, or null: another tool drew it, or a version of this plugin without them. */
    fun readSvg(svg: String): String? =
        root(svg)?.attributes?.firstOrNull { it.name == SVG_ATTRIBUTE }?.value?.takeIf { VALUE.matches(it) }

    /** An attribute of the root and where it is in the file, with the space before it. */
    private class Attribute(val name: String, val value: String, val start: Int, val end: Int)
    private class Root(val nameEnd: Int, val attributes: List<Attribute>)

    /**
     * The first `<svg ...>` tag of the file, read one attribute at a time, so that text inside a value or inside the
     * diagram is never taken for the fingerprint. Null when there is none or it is cut short.
     */
    private fun root(svg: String): Root? {
        var at = -1
        do {
            at = svg.indexOf("<svg", at + 1)
            if (at < 0) return null
        } while (svg.getOrNull(at + 4).let { it == null || !(it.isWhitespace() || it == '>' || it == '/') })
        val nameEnd = at + 4
        val attributes = ArrayList<Attribute>()
        var i = nameEnd
        while (true) {
            val start = i
            while (i < svg.length && (svg[i].isWhitespace() || svg[i] == '/')) i++
            if (i >= svg.length) return null
            if (svg[i] == '>') return Root(nameEnd, attributes)
            val nameStart = i
            while (i < svg.length && !svg[i].isWhitespace() && svg[i] !in "=/>") i++
            val name = svg.substring(nameStart, i)
            while (i < svg.length && svg[i].isWhitespace()) i++
            if (svg.getOrNull(i) != '=') return null // XML has no attribute without a value
            i++
            while (i < svg.length && svg[i].isWhitespace()) i++
            val quote = svg.getOrNull(i)
            if (quote != '"' && quote != '\'') return null
            val end = svg.indexOf(quote, i + 1)
            if (end < 0) return null
            attributes += Attribute(name, svg.substring(i + 1, end), start, end + 1)
            i = end + 1
        }
    }

    /** [png] with the fingerprint of [source] right after its header. Not a PNG: unchanged. */
    fun stampPng(png: ByteArray, source: String): ByteArray {
        if (!isPng(png)) return png
        val data = (PNG_KEYWORD + Char(0) + of(source)).toByteArray(Charsets.ISO_8859_1)
        val body = "tEXt".toByteArray(Charsets.US_ASCII) + data
        val crc = CRC32().apply { update(body) }.value.toInt()
        val out = ByteArrayOutputStream(png.size + data.size + 12)
        out.write(png, 0, AFTER_IHDR)
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(body)
        out.write(ByteBuffer.allocate(4).putInt(crc).array())
        out.write(png, AFTER_IHDR, png.size - AFTER_IHDR)
        return out.toByteArray()
    }

    /** The fingerprint a PNG carries, or null. Stops at the first chunk that doesn't fit in the file. */
    fun readPng(png: ByteArray): String? {
        if (!isPng(png)) return null
        var at = AFTER_IHDR
        while (at + 12 <= png.size) {
            val length = ByteBuffer.wrap(png, at, 4).int
            if (length < 0 || length > png.size - at - 12) return null
            val type = String(png, at + 4, 4, Charsets.US_ASCII)
            if (type == "IEND") return null
            if (type == "tEXt") {
                val text = String(png, at + 8, length, Charsets.ISO_8859_1)
                if (text.substringBefore(Char(0)) == PNG_KEYWORD) return text.substringAfter(Char(0), "").takeIf { VALUE.matches(it) }
            }
            at += 12 + length
        }
        return null
    }

    private fun isPng(bytes: ByteArray): Boolean =
        bytes.size >= AFTER_IHDR && PNG_SIGNATURE.indices.all { bytes[it] == PNG_SIGNATURE[it] } &&
            String(bytes, 12, 4, Charsets.US_ASCII) == "IHDR" && ByteBuffer.wrap(bytes, 8, 4).int == 13
}
