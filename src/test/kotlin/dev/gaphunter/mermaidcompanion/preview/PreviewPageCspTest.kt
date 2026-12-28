package dev.gaphunter.mermaidcompanion.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The preview, the export renderer and the compare dialog all load [PreviewPage.html]. Its
 * Content-Security-Policy is what keeps a third-party diagram from making the browser fetch anything:
 * a remote image shape, an `<img>` in a label, a `url()` in themeCSS or a `<video>` element. These tests
 * read the policy from the page the browser gets, not from a constant.
 */
class PreviewPageCspTest {

    private val page = PreviewPage.html("/* mermaid */", "/* companion */")

    private fun policy(): Map<String, List<String>> {
        val meta = Regex("""<meta http-equiv="Content-Security-Policy" content="([^"]*)">""").find(page)
        assertNotNull("the preview page declares no Content-Security-Policy", meta)
        val directives = meta!!.groupValues[1].split(';').map { it.trim() }.filter { it.isNotEmpty() }
        val names = directives.map { it.substringBefore(' ') }
        assertEquals("a directive is declared twice: $names", names.size, names.toSet().size)
        return directives.associate { directive ->
            val parts = directive.split(Regex("\\s+"))
            parts[0] to parts.drop(1)
        }
    }

    @Test
    fun thePolicyComesFirstInTheHead() {
        policy()
        val head = page.substringAfter("<head>").trimStart()
        assertTrue("the policy is not the first element of <head>", head.startsWith("<meta http-equiv=\"Content-Security-Policy\""))
        val metaAt = page.indexOf("<meta http-equiv=\"Content-Security-Policy\"")
        assertTrue("a style comes before the policy", metaAt < page.indexOf("<style"))
        assertTrue("a script comes before the policy", metaAt < page.indexOf("<script"))
    }

    @Test
    fun everythingIsBlockedByDefault() {
        assertEquals(listOf("'none'"), policy()["default-src"])
    }

    @Test
    fun noDirectiveAllowsAnOrigin() {
        // No http(s), no wildcard, no 'self' (the page's own origin could reach local files), no eval.
        val allowed = setOf("'none'", "'unsafe-inline'", "data:", "blob:")
        for ((name, sources) in policy()) {
            assertTrue("$name allows $sources", allowed.containsAll(sources))
        }
    }

    @Test
    fun scriptsAndStylesRunOnlyInline() {
        val policy = policy()
        assertEquals(listOf("'unsafe-inline'"), policy["script-src"])
        assertEquals(listOf("'unsafe-inline'"), policy["style-src"])
    }

    @Test
    fun imagesAndFontsComeOnlyFromDataOrBlobUrls() {
        val policy = policy()
        assertEquals(listOf("data:", "blob:"), policy["img-src"])
        assertEquals(listOf("data:"), policy["font-src"])
    }

    @Test
    fun noOtherFetchDirectiveReopensTheNetwork() {
        val policy = policy()
        for (name in listOf("connect-src", "media-src", "frame-src", "child-src", "worker-src", "object-src", "manifest-src")) {
            val sources = policy[name]
            assertTrue("$name reopens the network: $sources", sources == null || sources == listOf("'none'"))
        }
    }

    @Test
    fun baseUrlAndFormTargetsAreLocked() {
        val policy = policy()
        assertEquals(listOf("'none'"), policy["base-uri"])
        assertEquals(listOf("'none'"), policy["form-action"])
    }
}
