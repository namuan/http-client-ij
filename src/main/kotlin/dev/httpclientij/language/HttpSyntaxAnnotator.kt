package dev.httpclientij.language

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement

class HttpSyntaxAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element.node.elementType == HttpTokenTypes.SEPARATOR) {
            annotate(element, holder, HttpSyntaxAttributes.SEPARATOR, 0, element.text.trimEnd('\r', '\n').length)
            return
        }
        if (element !is HttpRequestElement) return
        annotateRequest(element, holder)
    }

    private fun annotateRequest(element: HttpRequestElement, holder: AnnotationHolder) {
        val source = element.text
        val responseHandlers = HttpResponseHandlerRegionDetector.findAll(source)
        annotateResponseHandlers(element, holder, source, responseHandlers)
        var mode = Mode.PREAMBLE
        for (line in lines(source)) {
            when (mode) {
                Mode.PREAMBLE -> {
                    if (line.text.isBlank()) continue
                    if (isComment(line.text)) {
                        annotate(element, holder, HttpSyntaxAttributes.COMMENT, line.start, line.end)
                        continue
                    }
                    val declaration = fileVariablePattern.matchEntire(line.text)
                    if (declaration != null) {
                        val name = declaration.groups[1]!!
                        annotate(element, holder, HttpSyntaxAttributes.FILE_VARIABLE, line.start + name.range.first - 1, line.start + name.range.last + 1)
                        val equals = line.text.indexOf('=', name.range.last + 1)
                        annotate(element, holder, HttpSyntaxAttributes.HEADER_DELIMITER, line.start + equals, line.start + equals + 1)
                        val valueStart = (equals + 1 until line.text.length).firstOrNull { line.text[it] != ' ' && line.text[it] != '\t' }
                            ?: line.text.length
                        annotateTextWithVariables(
                            element,
                            holder,
                            line.text,
                            line.start,
                            valueStart,
                            line.text.length,
                            HttpSyntaxAttributes.HEADER_VALUE
                        )
                        continue
                    }
                    val requestLine = requestLinePattern.matchEntire(line.text)
                    if (requestLine == null) {
                        mode = Mode.BODY
                        continue
                    }
                    annotateGroup(element, holder, line.start, requestLine, 1, HttpSyntaxAttributes.REQUEST_METHOD)
                    requestLine.groups[3]?.let { version ->
                        annotate(element, holder, HttpSyntaxAttributes.HTTP_VERSION, line.start + version.range.first, line.start + version.range.last + 1)
                    }
                    val url = requestLine.groups[2]!!
                    annotateTextWithVariables(
                        element,
                        holder,
                        line.text,
                        line.start,
                        url.range.first,
                        url.range.last + 1,
                        HttpSyntaxAttributes.REQUEST_URL
                    )
                    mode = Mode.HEADERS
                }
                Mode.HEADERS -> {
                    if (line.text.isBlank()) {
                        mode = Mode.BODY
                        continue
                    }
                    if (isComment(line.text)) {
                        annotate(element, holder, HttpSyntaxAttributes.COMMENT, line.start, line.end)
                        continue
                    }
                    val colon = line.text.indexOf(':')
                    if (colon <= 0) continue
                    val name = line.text.substring(0, colon)
                    if (!name.all(::isHeaderNameCharacter)) continue
                    annotate(element, holder, HttpSyntaxAttributes.HEADER_NAME, line.start, line.start + colon)
                    annotate(element, holder, HttpSyntaxAttributes.HEADER_DELIMITER, line.start + colon, line.start + colon + 1)
                    val valueStart = (colon + 1 until line.text.length).firstOrNull { line.text[it] != ' ' && line.text[it] != '\t' }
                        ?: line.text.length
                    annotateTextWithVariables(
                        element,
                        holder,
                        line.text,
                        line.start,
                        valueStart,
                        line.text.length,
                        HttpSyntaxAttributes.HEADER_VALUE
                    )
                }
                Mode.BODY -> if (responseHandlers.none { line.start < it.endOffset && line.end >= it.openingStart }) {
                    annotateVariables(element, holder, line)
                }
            }
        }
    }

    private fun annotateResponseHandlers(
        element: HttpRequestElement,
        holder: AnnotationHolder,
        source: String,
        regions: List<HttpResponseHandlerRegion>
    ) {
        regions.forEach { region ->
            annotate(element, holder, HttpSyntaxAttributes.RESPONSE_HANDLER_DELIMITER, region.openingStart, region.openingEnd)
            region.closingStart?.let { closingStart ->
                annotate(element, holder, HttpSyntaxAttributes.RESPONSE_HANDLER_DELIMITER, closingStart, region.closingEnd)
            }
            val codeEnd = region.closingStart ?: region.endOffset
            HttpResponseHandlerSyntaxHighlighter.highlights(source, region.codeStart, codeEnd).forEach { highlight ->
                annotate(element, holder, highlight.attributes, highlight.start, highlight.end)
            }
        }
    }

    private fun annotateGroup(
        element: HttpRequestElement,
        holder: AnnotationHolder,
        lineStart: Int,
        match: MatchResult,
        groupIndex: Int,
        attributes: TextAttributesKey
    ) {
        val group = match.groups[groupIndex] ?: return
        annotate(element, holder, attributes, lineStart + group.range.first, lineStart + group.range.last + 1)
    }

    private fun annotateTextWithVariables(
        element: HttpRequestElement,
        holder: AnnotationHolder,
        text: String,
        textOffset: Int,
        start: Int,
        end: Int,
        attributes: TextAttributesKey
    ) {
        if (start >= end) return
        val value = text.substring(start, end)
        val relativeStart = textOffset + start
        var cursor = 0
        for (match in variableReferencePattern.findAll(value)) {
            if (match.range.first > cursor) {
                annotate(element, holder, attributes, relativeStart + cursor, relativeStart + match.range.first)
            }
            annotate(
                element,
                holder,
                HttpSyntaxAttributes.VARIABLE_REFERENCE,
                relativeStart + match.range.first,
                relativeStart + match.range.last + 1
            )
            cursor = match.range.last + 1
        }
        if (cursor < value.length) annotate(element, holder, attributes, relativeStart + cursor, relativeStart + value.length)
    }

    private fun annotateVariables(element: HttpRequestElement, holder: AnnotationHolder, line: Line) {
        for (match in variableReferencePattern.findAll(line.text)) {
            annotate(
                element,
                holder,
                HttpSyntaxAttributes.VARIABLE_REFERENCE,
                line.start + match.range.first,
                line.start + match.range.last + 1
            )
        }
    }

    private fun annotate(
        element: PsiElement,
        holder: AnnotationHolder,
        attributes: TextAttributesKey,
        start: Int,
        end: Int
    ) {
        if (start >= end) return
        val baseOffset = element.textRange.startOffset
        holder.newSilentAnnotation(HighlightSeverity.INFORMATION)
            .range(TextRange(baseOffset + start, baseOffset + end))
            .textAttributes(attributes)
            .create()
    }

    private fun lines(source: String): List<Line> {
        val result = mutableListOf<Line>()
        var start = 0
        while (start < source.length) {
            val newline = source.indexOf('\n', start)
            val end = if (newline < 0) source.length else newline
            val contentEnd = if (end > start && source[end - 1] == '\r') end - 1 else end
            result += Line(source.substring(start, contentEnd), start, contentEnd)
            if (newline < 0) break
            start = newline + 1
        }
        return result
    }

    private fun isComment(line: String): Boolean {
        val trimmed = line.trimStart()
        return trimmed.startsWith('#') || trimmed.startsWith("//")
    }

    private fun isHeaderNameCharacter(character: Char): Boolean =
        character.isLetterOrDigit() || character in "!#$%&'*+-.^_`|~"

    private enum class Mode {
        PREAMBLE,
        HEADERS,
        BODY
    }

    private data class Line(val text: String, val start: Int, val end: Int)

    private companion object {
        val requestLinePattern = Regex("""^([!#$%&'*+.^_`|~0-9A-Za-z-]+)[ \t]+((?:[^\s{}]|\{\{[^{}]*}})+)(?:[ \t]+(HTTP/1\.1))?$""")
        val fileVariablePattern = Regex("""^[ \t]*@([A-Za-z0-9_.-]+)[ \t]*=[ \t]*(.*)$""")
        val variableReferencePattern = Regex("""\{\{\s*[^{}\s]+(?:\s*}})?""")
    }
}
