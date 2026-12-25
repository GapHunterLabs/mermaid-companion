package dev.gaphunter.mermaidcompanion.preview

/**
 * The preview's HTML shell: a viewport that clips, a stage that is
 * translated/scaled for zoom and pan, and an error bar that keeps the last
 * good diagram visible while the current text doesn't parse. The element
 * ids are the contract with `preview/companion-preview.js` (checked in
 * PreviewPageTest).
 */
object PreviewPage {
    val ELEMENT_IDS = listOf("viewport", "stage", "error", "mermaid-lib")

    val companionScript: String by lazy {
        val stream = PreviewPage::class.java.getResourceAsStream("/preview/companion-preview.js")
            ?: error("companion-preview.js resource missing from plugin jar")
        stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /**
     * Mermaid and the companion script are inlined, so scripts and styles run inline; everything else is
     * blocked, above all any request to the network. A diagram can still name a remote image, a `url()` in
     * themeCSS or a `<video>`, but the browser never asks for it. Images and fonts load only from data: and
     * blob: URLs, which the PNG export draws through. The export iframe has no src, so it inherits this
     * policy. It is the first element of `<head>`, before anything it has to cover (checked in
     * PreviewPageCspTest).
     */
    const val CONTENT_SECURITY_POLICY =
        "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; " +
            "font-src data:; base-uri 'none'; form-action 'none'"

    fun html(mermaidScript: String, companionScript: String): String = """
        <html>
          <head>
            <meta http-equiv="Content-Security-Policy" content="$CONTENT_SECURITY_POLICY">
            <style>
              html, body { margin: 0; height: 100%; overflow: hidden; background: #ffffff; }
              #viewport { position: absolute; inset: 0; overflow: hidden; cursor: grab; }
              #stage { position: absolute; left: 0; top: 0; transform-origin: 0 0; }
              #stage .node, #stage .cluster, #stage .actor, #stage .actor-man { cursor: pointer; }
              #error { display: none; position: absolute; left: 0; right: 0; top: 0; z-index: 1;
                       padding: 4px 8px; font: 12px sans-serif; background: #fdecea; color: #611a15; }
            </style>
          </head>
          <body>
            <div id="error"></div>
            <div id="viewport"><div id="stage"></div></div>
            <script id="mermaid-lib">$mermaidScript</script>
            <script>$companionScript</script>
          </body>
        </html>
    """.trimIndent()
}
