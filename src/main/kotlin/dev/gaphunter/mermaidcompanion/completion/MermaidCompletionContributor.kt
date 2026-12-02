package dev.gaphunter.mermaidcompanion.completion

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext
import dev.gaphunter.mermaidcompanion.lang.MermaidLanguage

/**
 * Completion in Mermaid files and in Markdown ```mermaid blocks: diagram types, keywords of the current type,
 * ids already used, node shapes and configuration keys and values (see [MermaidCompletionModel]).
 */
class MermaidCompletionContributor : CompletionContributor() {
    init {
        extend(CompletionType.BASIC, PlatformPatterns.psiElement().withLanguage(MermaidLanguage), Provider())
    }

    private class Provider : CompletionProvider<CompletionParameters>() {
        override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
            val file = parameters.originalFile
            val text = file.viewProvider.document?.text ?: file.text
            val offset = parameters.offset.coerceIn(0, text.length)
            // Mermaid ids and shape names contain '-': complete the whole word, not just the part after it.
            val prefix = text.substring(0, offset).takeLastWhile { it.isLetterOrDigit() || it == '_' || it == '-' }
            val suggestions = MermaidCompletionModel.suggest(text, offset)
            val set = result.withPrefixMatcher(prefix)
            for (item in suggestions.items) {
                set.addElement(LookupElementBuilder.create(item.text).withTypeText(item.typeText, true))
            }
            if (suggestions.context != MermaidCompletionModel.Context.BODY) set.stopHere()
        }
    }
}
