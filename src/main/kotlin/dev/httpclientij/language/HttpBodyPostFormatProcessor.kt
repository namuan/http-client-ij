package dev.httpclientij.language

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.impl.source.codeStyle.PostFormatProcessor
import dev.httpclientij.core.HttpBodyFormatResult
import dev.httpclientij.core.HttpRequestBodyFormatter

class HttpBodyPostFormatProcessor : PostFormatProcessor {
    override fun processElement(source: PsiElement, settings: CodeStyleSettings): PsiElement {
        val file = source.containingFile
        if (file is HttpPsiFile) processText(file, source.textRange, settings)
        return source
    }

    override fun processText(source: PsiFile, range: TextRange, settings: CodeStyleSettings): TextRange {
        if (source !is HttpPsiFile) return range
        val document = PsiDocumentManager.getInstance(source.project).getDocument(source) ?: return range
        val rangeStart = range.startOffset.coerceIn(0, document.textLength)
        val rangeEnd = range.endOffset.coerceIn(rangeStart, document.textLength)
        val indentOptions = settings.getIndentOptions(source.fileType)
        val indentUnit = if (indentOptions.USE_TAB_CHARACTER) "\t" else " ".repeat(indentOptions.INDENT_SIZE.coerceAtLeast(0))
        val replacements = HttpRequestBodyFormatter.formatAll(document.text, rangeStart, rangeEnd, indentUnit)
            .filter { result ->
                document.getText(TextRange(result.startOffset, result.endOffset)) != result.body
            }
        if (replacements.isEmpty()) return range
        val delta = replacements.sumOf { it.body.length - (it.endOffset - it.startOffset) }
        for (replacement in replacements.sortedByDescending(HttpBodyFormatResult.Formatted::startOffset)) {
            document.replaceString(replacement.startOffset, replacement.endOffset, replacement.body)
        }
        return TextRange(range.startOffset, range.endOffset + delta)
    }
}
