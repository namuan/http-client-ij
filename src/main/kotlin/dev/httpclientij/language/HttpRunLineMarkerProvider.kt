package dev.httpclientij.language

import com.intellij.codeInsight.daemon.GutterIconNavigationHandler
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import dev.httpclientij.action.HttpRunActionSupport
import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.RequestParseResult

class HttpRunLineMarkerProvider : LineMarkerProvider {
    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? {
        if (element !is HttpRequestElement) return null
        val localOffset = requestLineOffset(element.text) ?: return null
        val file = element.containingFile
        val absoluteOffset = element.textRange.startOffset + localOffset
        if (HttpRequestParser.parseAt(file.text, absoluteOffset) !is RequestParseResult.Success) return null
        val localLineEnd = element.text.indexOf('\n', localOffset).let { if (it < 0) element.text.length else it }
        val range = TextRange(element.textRange.startOffset + localOffset, element.textRange.startOffset + localLineEnd)
        val handler = GutterIconNavigationHandler<PsiElement> { event, target ->
            val targetFile = target.containingFile
            val targetOffset = target.textRange.startOffset + (requestLineOffset(target.text) ?: 0)
            HttpRunActionSupport.showGutterRunOptions(
                target.project,
                targetFile.text,
                targetOffset,
                targetFile.virtualFile?.path,
                event
            )
        }
        return LineMarkerInfo(
            element,
            range,
            AllIcons.Actions.Execute,
            { "Run HTTP request" },
            handler,
            GutterIconRenderer.Alignment.LEFT,
            { "Run HTTP request" }
        )
    }

    private fun requestLineOffset(source: String): Int? {
        var offset = 0
        for (line in source.splitToSequence('\n')) {
            val text = line.removeSuffix("\r")
            val trimmed = text.trimStart()
            if (text.isNotBlank() && !trimmed.startsWith('#') && !trimmed.startsWith("//") && !fileVariablePattern.matches(text)) {
                return offset
            }
            offset += line.length + 1
        }
        return null
    }

    private companion object {
        val fileVariablePattern = Regex("^[ \\t]*@[A-Za-z0-9_.-]+[ \\t]*=.*$")
    }
}
