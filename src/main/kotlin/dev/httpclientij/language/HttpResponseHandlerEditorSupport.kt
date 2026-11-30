package dev.httpclientij.language

import com.intellij.openapi.editor.colors.TextAttributesKey

internal data class HttpResponseHandlerRegion(
    val openingStart: Int,
    val openingEnd: Int,
    val codeStart: Int,
    val closingStart: Int?,
    val closingEnd: Int,
    val endOffset: Int
) {
    fun containsCode(offset: Int): Boolean =
        offset >= codeStart && if (closingStart == null) offset <= endOffset else offset < closingStart
}

internal object HttpResponseHandlerRegionDetector {
    private val openingPattern = Regex("""^[ \t]*>[ \t]*\{%""")
    private val separatorPattern = Regex("""^\s*###(?:\s+.*)?\s*$""")

    fun findAll(source: String): List<HttpResponseHandlerRegion> {
        val result = mutableListOf<HttpResponseHandlerRegion>()
        var pending: PendingHandler? = null
        for (line in lines(source)) {
            if (pending == null) {
                val opening = openingPattern.find(line.text) ?: continue
                val codeStart = line.start + opening.range.last + 1
                val sameLineClosing = line.text.lastIndexOf("%}").takeIf {
                    it >= opening.range.last + 1 && line.text.substring(it + 2).isBlank()
                }
                if (sameLineClosing != null) {
                    val closingStart = line.start + sameLineClosing
                    result += HttpResponseHandlerRegion(
                        openingStart = line.start + opening.range.first,
                        openingEnd = codeStart,
                        codeStart = codeStart,
                        closingStart = closingStart,
                        closingEnd = closingStart + 2,
                        endOffset = closingStart + 2
                    )
                } else {
                    pending = PendingHandler(
                        openingStart = line.start + opening.range.first,
                        openingEnd = codeStart,
                        codeStart = codeStart
                    )
                }
                continue
            }
            if (separatorPattern.matches(line.text)) {
                result += pending.toRegion(null, line.start, line.start)
                pending = null
                continue
            }
            if (line.text.trim() == "%}") {
                val closingStart = line.start + line.text.indexOf("%}")
                result += pending.toRegion(closingStart, closingStart + 2, closingStart + 2)
                pending = null
            }
        }
        pending?.let { result += it.toRegion(null, source.length, source.length) }
        return result
    }

    fun findContaining(source: String, offset: Int): HttpResponseHandlerRegion? =
        findAll(source).firstOrNull { it.containsCode(offset) }

    private fun lines(source: String): List<SourceLine> {
        val result = mutableListOf<SourceLine>()
        var start = 0
        while (start < source.length) {
            val newline = source.indexOf('\n', start)
            val end = if (newline < 0) source.length else newline
            val contentEnd = if (end > start && source[end - 1] == '\r') end - 1 else end
            result += SourceLine(source.substring(start, contentEnd), start)
            if (newline < 0) break
            start = newline + 1
        }
        return result
    }

    private data class SourceLine(val text: String, val start: Int)

    private data class PendingHandler(val openingStart: Int, val openingEnd: Int, val codeStart: Int) {
        fun toRegion(closingStart: Int?, closingEnd: Int, endOffset: Int) = HttpResponseHandlerRegion(
            openingStart,
            openingEnd,
            codeStart,
            closingStart,
            closingEnd,
            endOffset
        )
    }
}

internal data class HttpResponseHandlerCompletionContext(
    val prefix: String,
    val replacementStart: Int,
    val memberPath: String
)

internal object HttpResponseHandlerCompletionContextDetector {
    private val identifierPattern = Regex("[A-Za-z_$][A-Za-z0-9_$]*$")
    private val memberPathPattern = Regex("""((?:client|response|request|console)(?:\s*\.\s*[A-Za-z_$][A-Za-z0-9_$]*)*)\s*\.\s*$""")

    fun detect(source: String, offset: Int): HttpResponseHandlerCompletionContext? {
        val region = HttpResponseHandlerRegionDetector.findContaining(source, offset) ?: return null
        if (isInsideStringOrComment(source, region.codeStart, offset)) return null
        val lineStart = if (offset == 0) 0 else source.lastIndexOf('\n', offset - 1) + 1
        val linePrefix = source.substring(lineStart, offset)
        val prefix = identifierPattern.find(linePrefix)?.value.orEmpty()
        val beforePrefix = linePrefix.dropLast(prefix.length)
        val memberPath = memberPathPattern.find(beforePrefix)?.groupValues?.get(1)
            ?.replace(Regex("\\s+"), "")
            ?: return null
        return HttpResponseHandlerCompletionContext(
            prefix = prefix,
            replacementStart = offset - prefix.length,
            memberPath = memberPath
        )
    }

    private fun isInsideStringOrComment(source: String, start: Int, end: Int): Boolean {
        var quote: Char? = null
        var escaped = false
        var lineComment = false
        var blockComment = false
        var index = start
        while (index < end) {
            val current = source[index]
            val next = source.getOrNull(index + 1)
            when {
                lineComment -> if (current == '\n') lineComment = false
                blockComment -> if (current == '*' && next == '/') {
                    blockComment = false
                    index++
                }
                quote != null -> when {
                    escaped -> escaped = false
                    current == '\\' -> escaped = true
                    current == quote -> quote = null
                }
                current == '/' && next == '/' -> {
                    lineComment = true
                    index++
                }
                current == '/' && next == '*' -> {
                    blockComment = true
                    index++
                }
                current == '\'' || current == '"' || current == '`' -> quote = current
            }
            index++
        }
        return quote != null || lineComment || blockComment
    }
}

internal data class HttpResponseHandlerHighlight(
    val start: Int,
    val end: Int,
    val attributes: TextAttributesKey
)

internal object HttpResponseHandlerSyntaxHighlighter {
    private val keywords = setOf(
        "async", "await", "break", "case", "catch", "const", "continue", "debugger", "default", "delete",
        "do", "else", "finally", "for", "function", "if", "in", "instanceof", "let", "new", "of", "return",
        "switch", "throw", "try", "typeof", "var", "void", "while", "yield"
    )
    private val constants = setOf("false", "null", "true", "undefined")
    private val numberPattern = Regex("""(?:0[xX][0-9a-fA-F_]+|0[bB][01_]+|0[oO][0-7_]+|(?:[0-9][0-9_]*\.?[0-9_]*|\.[0-9][0-9_]*)(?:[eE][+-]?[0-9_]+)?)""")

    fun highlights(source: String, start: Int, end: Int): List<HttpResponseHandlerHighlight> {
        val result = mutableListOf<HttpResponseHandlerHighlight>()
        var index = start
        while (index < end) {
            val current = source[index]
            val next = source.getOrNull(index + 1)
            when {
                current == '/' && next == '/' -> {
                    val tokenEnd = source.indexOf('\n', index).let { if (it < 0 || it > end) end else it }
                    result += HttpResponseHandlerHighlight(index, tokenEnd, HttpSyntaxAttributes.RESPONSE_HANDLER_COMMENT)
                    index = tokenEnd
                }
                current == '/' && next == '*' -> {
                    val markerEnd = source.indexOf("*/", index + 2).let { if (it < 0 || it + 2 > end) end else it + 2 }
                    result += HttpResponseHandlerHighlight(index, markerEnd, HttpSyntaxAttributes.RESPONSE_HANDLER_BLOCK_COMMENT)
                    index = markerEnd
                }
                current == '\'' || current == '"' || current == '`' -> {
                    val tokenEnd = scanString(source, index, end, current)
                    result += HttpResponseHandlerHighlight(index, tokenEnd, HttpSyntaxAttributes.RESPONSE_HANDLER_STRING)
                    index = tokenEnd
                }
                current.isDigit() || current == '.' && next?.isDigit() == true -> {
                    val tokenEnd = numberPattern.find(source, index)?.takeIf { it.range.first == index }?.range?.last?.plus(1)
                        ?: index + 1
                    result += HttpResponseHandlerHighlight(index, tokenEnd, HttpSyntaxAttributes.RESPONSE_HANDLER_NUMBER)
                    index = tokenEnd
                }
                current.isLetter() || current == '_' || current == '$' -> {
                    var tokenEnd = index + 1
                    while (tokenEnd < end && (source[tokenEnd].isLetterOrDigit() || source[tokenEnd] == '_' || source[tokenEnd] == '$')) tokenEnd++
                    val word = source.substring(index, tokenEnd)
                    val attributes = when {
                        word in keywords -> HttpSyntaxAttributes.RESPONSE_HANDLER_KEYWORD
                        word in constants -> HttpSyntaxAttributes.RESPONSE_HANDLER_CONSTANT
                        else -> null
                    }
                    if (attributes != null) result += HttpResponseHandlerHighlight(index, tokenEnd, attributes)
                    index = tokenEnd
                }
                else -> index++
            }
        }
        return result
    }

    private fun scanString(source: String, start: Int, end: Int, quote: Char): Int {
        var index = start + 1
        var escaped = false
        while (index < end) {
            val current = source[index]
            when {
                escaped -> escaped = false
                current == '\\' -> escaped = true
                current == quote -> return index + 1
            }
            index++
        }
        return end
    }
}
