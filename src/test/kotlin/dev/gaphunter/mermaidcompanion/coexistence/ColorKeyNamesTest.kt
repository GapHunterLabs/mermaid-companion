package dev.gaphunter.mermaidcompanion.coexistence

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.gaphunter.mermaidcompanion.highlighting.MermaidColorSettingsPage
import dev.gaphunter.mermaidcompanion.lang.MermaidHighlighterColors

/**
 * The name of a color key is shared by the whole IDE. When two plugins register the same name with different defaults,
 * the IDE reports an error against the second one, and a color changed for one plugin changes in the other.
 */
class ColorKeyNamesTest : BasePlatformTestCase() {

    fun `test another Mermaid plugin can register the plain names first`() {
        for (name in PLAIN_NAMES) {
            TextAttributesKey.createTextAttributesKey(name, DefaultLanguageHighlighterColors.LABEL)
        }

        val shown = MermaidColorSettingsPage().attributeDescriptors.map { it.key.externalName }

        assertEquals(emptySet<String>(), shown.toSet() intersect PLAIN_NAMES)
    }

    fun `test every color key carries the name of this plugin`() {
        val keys = MermaidHighlighterColors::class.java.declaredFields
            .filter { it.type == TextAttributesKey::class.java }
            .map { it.isAccessible = true; (it.get(MermaidHighlighterColors) as TextAttributesKey).externalName }

        assertEquals(PLAIN_NAMES.size, keys.size)
        assertEquals(emptyList<String>(), keys.filterNot { it.startsWith("MERMAID_COMPANION_") })
        assertEquals("two colors share a name", keys.size, keys.toSet().size)
    }

    fun `test the settings page lists every color key`() {
        val page = MermaidColorSettingsPage()

        assertEquals(PLAIN_NAMES.size, page.attributeDescriptors.map { it.key }.toSet().size)
    }

    private companion object {
        /** The names used up to 2026.5.1. Other Mermaid plugins use some of them. */
        val PLAIN_NAMES = setOf(
            "MERMAID_COMMENT", "MERMAID_STRING", "MERMAID_BRACKETS", "MERMAID_PARENS", "MERMAID_BRACES", "MERMAID_ARROW",
            "MERMAID_KNOWN_KEYWORD", "MERMAID_DIAGRAM_TYPE", "MERMAID_BAD_CHARACTER", "MERMAID_UNTERMINATED_STRING",
        )
    }
}
