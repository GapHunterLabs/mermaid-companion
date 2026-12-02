package dev.gaphunter.mermaidcompanion.markdown

import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.lang.Language
import dev.gaphunter.mermaidcompanion.coexistence.EditorOwnership
import dev.gaphunter.mermaidcompanion.lang.MermaidLanguage
import org.intellij.plugins.markdown.injection.CodeFenceLanguageProvider

/**
 * Makes ```mermaid blocks in Markdown files Mermaid Companion code: keyword colors, syntax validation and
 * completion inside the block. Registered only when the Markdown plugin is installed. When the user handed
 * Mermaid editing to JetBrains's own Mermaid plugin (Tools menu), this steps aside so that plugin keeps the
 * blocks too; without that plugin the Markdown plugin's own provider leaves the blocks as plain text.
 */
class MermaidFenceLanguageProvider : CodeFenceLanguageProvider {

    override fun getLanguageByInfoString(infoString: String): Language? =
        if (MarkdownMermaidBlocks.isMermaidInfo(infoString) && !EditorOwnership.defersToNative()) MermaidLanguage else null

    override fun getCompletionVariantsForInfoString(parameters: CompletionParameters): List<LookupElement> =
        if (EditorOwnership.defersToNative()) emptyList() else listOf(LookupElementBuilder.create("mermaid"))
}
