package dev.httpclientij.language

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import dev.httpclientij.core.FileVariableParseResult
import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.HttpVariableResolver
import dev.httpclientij.core.RequestParseResult

class HttpRequestAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is HttpRequestElement) return
        val source = element.text
        val fileOffset = element.textRange.startOffset
        val parsed = HttpRequestParser.parseAt(source, 0)
        if (parsed is RequestParseResult.Failure && !parsed.message.startsWith("No HTTP request")) {
            annotate(holder, fileOffset + parsed.offset, element.containingFile.textLength, parsed.message)
        }
        val file = element.containingFile
        val firstRequest = file.children.firstOrNull { it is HttpRequestElement }
        if (element == firstRequest) {
            val variables = HttpVariableResolver.parseFileVariables(file.text)
            if (variables is FileVariableParseResult.Failure) {
                annotate(holder, variables.offset, file.textLength, variables.message)
            }
        }
    }

    private fun annotate(holder: AnnotationHolder, offset: Int, fileLength: Int, message: String) {
        if (fileLength == 0) return
        val start = offset.coerceIn(0, fileLength - 1)
        holder.newAnnotation(HighlightSeverity.ERROR, message)
            .range(TextRange(start, start + 1))
            .create()
    }
}
