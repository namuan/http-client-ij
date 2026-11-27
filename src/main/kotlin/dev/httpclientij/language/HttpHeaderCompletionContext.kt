package dev.httpclientij.language

internal sealed interface HttpHeaderCompletionContext {
    val prefix: String

    data class HeaderName(
        override val prefix: String,
        val appendDelimiter: Boolean,
        val replacementStart: Int
    ) : HttpHeaderCompletionContext
    data class HeaderValue(
        val name: String,
        override val prefix: String,
        val replacementStart: Int
    ) : HttpHeaderCompletionContext
}

internal object HttpHeaderCompletionContextDetector {
    private val requestLinePattern = Regex("""^[!#$%&'*+.^_`|~0-9A-Za-z-]+[ \t]+\S+(?:[ \t]+HTTP/1\.1)?$""")
    private val separatorPattern = Regex("""^\s*###(?:\s+.*)?$""")
    private val headerNamePattern = Regex("""^[!#$%&'*+.^_`|~0-9A-Za-z-]+$""")
    private val fileVariablePattern = Regex("""^[ \t]*@[A-Za-z0-9_.-]+[ \t]*=.*$""")

    fun detect(source: String, offset: Int): HttpHeaderCompletionContext? {
        if (offset < 0 || offset > source.length) return null
        val lines = lines(source)
        val currentLineIndex = lines.indexOfFirst { offset >= it.start && offset <= it.end }
        if (currentLineIndex < 0) return null
        val currentLine = lines[currentLineIndex]
        val previousSeparator = (currentLineIndex downTo 0).firstOrNull { separatorPattern.matches(lines[it].text) }
        if (previousSeparator == currentLineIndex) return null
        val sectionStart = (previousSeparator ?: -1) + 1
        val requestLineIndex = (sectionStart..currentLineIndex).firstOrNull { index ->
            !isIgnorable(lines[index].text)
        } ?: return null
        if (!requestLinePattern.matches(lines[requestLineIndex].text)) return null
        if (currentLineIndex <= requestLineIndex) return null
        if ((requestLineIndex + 1 until currentLineIndex).any { lines[it].text.isBlank() }) return null

        val prefix = source.substring(currentLine.start, offset).removeSuffix("\r")
        val trimmedPrefix = prefix.trimStart()
        if (trimmedPrefix.startsWith('#') || trimmedPrefix.startsWith("//")) return null

        val prefixColon = prefix.indexOf(':')
        if (prefixColon >= 0) {
            val name = prefix.substring(0, prefixColon)
            if (!headerNamePattern.matches(name)) return null
            var valueStart = currentLine.start + prefixColon + 1
            while (valueStart < offset && (source[valueStart] == ' ' || source[valueStart] == '\t')) valueStart++
            return HttpHeaderCompletionContext.HeaderValue(
                name = name,
                prefix = source.substring(valueStart, offset),
                replacementStart = valueStart
            )
        }

        if (!prefix.all(::isHeaderNameCharacter)) return null
        val existingColon = currentLine.text.indexOf(':')
        return HttpHeaderCompletionContext.HeaderName(
            prefix = prefix,
            appendDelimiter = existingColon < 0,
            replacementStart = currentLine.start
        )
    }

    private fun lines(source: String): List<Line> {
        val result = mutableListOf<Line>()
        var start = 0
        while (start <= source.length) {
            val newline = source.indexOf('\n', start)
            val end = if (newline < 0) source.length else newline
            val text = source.substring(start, end).removeSuffix("\r")
            result += Line(start, end, text)
            if (newline < 0) break
            start = newline + 1
        }
        return result
    }

    private fun isIgnorable(line: String): Boolean =
        line.isBlank() || line.trimStart().startsWith('#') || line.trimStart().startsWith("//") || fileVariablePattern.matches(line)

    private fun isHeaderNameCharacter(character: Char): Boolean =
        character.isLetterOrDigit() || character in "!#$%&'*+-.^_`|~"

    private data class Line(val start: Int, val end: Int, val text: String)
}
