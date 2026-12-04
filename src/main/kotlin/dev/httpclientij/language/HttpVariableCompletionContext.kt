package dev.httpclientij.language

internal data class HttpVariableCompletionContext(
    val prefix: String,
    val replacementStart: Int,
    val appendClosingDelimiter: Boolean,
    val isDynamic: Boolean
)

internal object HttpVariableCompletionContextDetector {
    private val variableNamePattern = Regex("""[A-Za-z0-9_.-]*""")
    private val dynamicVariablePrefixPattern = Regex("""\$[A-Za-z0-9_.,() -]*""")
    private val requestLinePattern = Regex("""^[!#$%&'*+.^_`|~0-9A-Za-z-]+[ \t]+(?:[^\s{}]|\{\{[^{}]*}})+(?:[ \t]+HTTP/1\.1)?$""")
    private val separatorPattern = Regex("""^\s*###(?:\s+.*)?$""")
    private val fileVariablePattern = Regex("""^[ \t]*@[A-Za-z0-9_.-]+[ \t]*=.*$""")

    fun detect(source: String, offset: Int): HttpVariableCompletionContext? {
        if (offset < 0 || offset > source.length) return null
        if (HttpResponseHandlerRegionDetector.findContaining(source, offset) != null) return null
        val lineStart = if (offset == 0) 0 else source.lastIndexOf('\n', offset - 1) + 1
        val lineEndIndex = source.indexOf('\n', offset)
        val lineEnd = if (lineEndIndex < 0) source.length else lineEndIndex
        val linePrefix = source.substring(lineStart, offset).removeSuffix("\r")
        val trimmedPrefix = linePrefix.trimStart()
        if ((trimmedPrefix.startsWith('#') || trimmedPrefix.startsWith("//")) && !isInRequestBody(source, lineStart)) return null
        val opening = linePrefix.lastIndexOf("{{")
        if (opening < 0 || linePrefix.lastIndexOf("}}") > opening) return null
        val rawPrefix = linePrefix.substring(opening + 2)
        val leadingWhitespace = rawPrefix.takeWhile(Char::isWhitespace).length
        val expressionPrefix = rawPrefix.trimStart()
        val isDynamic = expressionPrefix.startsWith("$")
        val prefix = if (isDynamic) expressionPrefix else expressionPrefix.trimEnd()
        val isValidPrefix = if (isDynamic) dynamicVariablePrefixPattern.matches(prefix) else variableNamePattern.matches(prefix)
        if (!isValidPrefix) return null
        val suffix = source.substring(offset, lineEnd)
        val hasClosingDelimiter = suffix.trimStart().startsWith("}}")
        if (suffix.isNotEmpty() && !hasClosingDelimiter && suffix.any { !it.isWhitespace() }) return null
        return HttpVariableCompletionContext(
            prefix = prefix,
            replacementStart = lineStart + opening + 2 + leadingWhitespace,
            appendClosingDelimiter = !hasClosingDelimiter,
            isDynamic = isDynamic
        )
    }

    private fun isInRequestBody(source: String, lineStart: Int): Boolean {
        val previousLines = source.substring(0, lineStart).removeSuffix("\n").split('\n')
        val separator = previousLines.indexOfLast { separatorPattern.matches(it.removeSuffix("\r")) }
        val section = previousLines.drop(separator + 1).map { it.removeSuffix("\r") }
        val requestLine = section.indexOfFirst { line ->
            line.isNotBlank() && !line.trimStart().startsWith('#') && !line.trimStart().startsWith("//") && !fileVariablePattern.matches(line)
        }
        if (requestLine < 0 || !requestLinePattern.matches(section[requestLine])) return false
        return (requestLine + 1 until section.size).any { section[it].isBlank() }
    }
}
