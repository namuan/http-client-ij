package dev.httpclientij.language

internal sealed interface HttpRequestLineCompletionContext {
    val prefix: String
    val replacementStart: Int

    data class Method(
        override val prefix: String,
        override val replacementStart: Int
    ) : HttpRequestLineCompletionContext

    data class Url(
        val method: String,
        override val prefix: String,
        override val replacementStart: Int,
        val fullPrefix: String,
        val queryParameterName: Boolean
    ) : HttpRequestLineCompletionContext
}

internal object HttpRequestLineCompletionContextDetector {
    private val methodPrefixPattern = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]*$")
    private val separatorPattern = Regex("""^\s*###(?:\s+.*)?$""")
    private val fileVariablePattern = Regex("""^[ \t]*@[A-Za-z0-9_.-]+[ \t]*=.*$""")

    fun detect(source: String, offset: Int): HttpRequestLineCompletionContext? {
        if (offset < 0 || offset > source.length) return null
        val lines = lines(source)
        val currentLineIndex = lines.indexOfFirst { offset >= it.start && offset <= it.end }
        if (currentLineIndex < 0) return null
        val currentLine = lines[currentLineIndex]
        val previousSeparator = (currentLineIndex downTo 0).firstOrNull { separatorPattern.matches(lines[it].text) }
        if (previousSeparator == currentLineIndex) return null
        val sectionStart = (previousSeparator ?: -1) + 1
        val requestLineIndex = (sectionStart..currentLineIndex).firstOrNull { index -> !isIgnorable(lines[index].text) }
            ?: return null
        if (currentLineIndex != requestLineIndex) return null
        val linePrefix = source.substring(currentLine.start, offset).removeSuffix("\r")
        val trimmedPrefix = linePrefix.trimStart()
        if (trimmedPrefix.startsWith('#') || trimmedPrefix.startsWith("//")) return null
        val firstWhitespace = currentLine.text.indexOfFirst { it == ' ' || it == '\t' }
        if (firstWhitespace < 0 || offset <= currentLine.start + firstWhitespace) {
            if (!methodPrefixPattern.matches(linePrefix) || (linePrefix.isEmpty() && currentLine.text.isEmpty())) return null
            return HttpRequestLineCompletionContext.Method(linePrefix, currentLine.start)
        }
        val method = currentLine.text.substring(0, firstWhitespace)
        if (!methodPrefixPattern.matches(method)) return null
        var urlStartInLine = firstWhitespace
        while (urlStartInLine < currentLine.text.length && (currentLine.text[urlStartInLine] == ' ' || currentLine.text[urlStartInLine] == '\t')) {
            urlStartInLine++
        }
        val urlEndInLine = currentLine.text.indexOfFirstFrom(urlStartInLine) { it == ' ' || it == '\t' }
            .let { if (it < 0) currentLine.text.length else it }
        val urlStart = currentLine.start + urlStartInLine
        val urlEnd = currentLine.start + urlEndInLine
        if (offset < urlStart || offset > urlEnd) return null
        val urlPrefix = source.substring(urlStart, offset).removeSuffix("\r")
        if (urlPrefix.contains("{{") || urlPrefix.startsWith('#') || urlPrefix.startsWith("//")) return null
        val querySeparator = maxOf(urlPrefix.lastIndexOf('?'), urlPrefix.lastIndexOf('&'))
        if (querySeparator >= 0) {
            val queryPrefix = urlPrefix.substring(querySeparator + 1)
            if (!queryPrefix.contains('=')) {
                return HttpRequestLineCompletionContext.Url(
                    method,
                    queryPrefix,
                    urlStart + querySeparator + 1,
                    urlPrefix,
                    true
                )
            }
        }
        return HttpRequestLineCompletionContext.Url(method, urlPrefix, urlStart, urlPrefix, false)
    }

    private fun String.indexOfFirstFrom(startIndex: Int, predicate: (Char) -> Boolean): Int {
        for (index in startIndex until length) {
            if (predicate(this[index])) return index
        }
        return -1
    }

    private fun lines(source: String): List<Line> {
        val result = mutableListOf<Line>()
        var start = 0
        while (start <= source.length) {
            val newline = source.indexOf('\n', start)
            val end = if (newline < 0) source.length else newline
            result += Line(start, end, source.substring(start, end).removeSuffix("\r"))
            if (newline < 0) break
            start = newline + 1
        }
        return result
    }

    private fun isIgnorable(line: String): Boolean =
        line.isBlank() || line.trimStart().startsWith('#') || line.trimStart().startsWith("//") || fileVariablePattern.matches(line)

    private data class Line(val start: Int, val end: Int, val text: String)
}
