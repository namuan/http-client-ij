package dev.httpclientij.core

import java.net.URI
import java.util.Locale

object HttpRequestParser {
    private val requestLinePattern = Regex("""^([!#$%&'*+.^_`|~0-9A-Za-z-]+)[ \t]+((?:[^\s{}]|\{\{[^{}]*}})+)(?:[ \t]+(HTTP/1\.1))?$""")
    private val separatorPattern = Regex("""^\s*###(?:\s+(.*))?\s*$""")
    private val variablePattern = Regex("""\{\{[^{}]*}}""")
    private val fileVariablePattern = Regex("""^[ \t]*@[A-Za-z0-9_.-]+[ \t]*=.*$""")
    private val responseHandlerStartPattern = Regex("""^[ \t]*>[ \t]*\{%""")
    private val specialMethods = setOf("GRPC", "WEBSOCKET")

    fun parseAll(source: String): List<RequestParseResult> {
        val sections = segments(source)
        return if (sections.isEmpty()) {
            listOf(RequestParseResult.Failure("No HTTP requests in this document.", 0))
        } else {
            sections.map { parseSegment(source, it) }
        }
    }

    fun parseAt(source: String, offset: Int): RequestParseResult {
        if (offset < 0 || offset > source.length) {
            return RequestParseResult.Failure("Caret position is outside the document.", 0)
        }
        val segments = segments(source)
        val segment = segments.firstOrNull { offset >= it.rangeStart && offset < it.rangeEnd }
            ?: segments.lastOrNull { offset == source.length && it.rangeEnd == source.length }
            ?: return RequestParseResult.Failure("No HTTP request at the caret.", offset)
        return parseSegment(source, segment)
    }

    private fun parseSegment(source: String, segment: Segment): RequestParseResult {
        val lines = lines(source, segment.contentStart, segment.rangeEnd)
        val assertions = mutableListOf<HttpResponseAssertion>()
        fun collectAssertion(line: SourceLine): RequestParseResult.Failure? {
            val expression = HttpResponseAssertionParser.expressionFromComment(line.text) ?: return null
            return when (val parsed = HttpResponseAssertionParser.parse(expression)) {
                is HttpResponseAssertionParseResult.Failure -> RequestParseResult.Failure(parsed.message, line.start)
                is HttpResponseAssertionParseResult.Success -> {
                    assertions += parsed.assertion
                    null
                }
            }
        }
        var requestLineIndex = 0
        while (requestLineIndex < lines.size) {
            val line = lines[requestLineIndex]
            collectAssertion(line)?.let { return it }
            if (!isIgnorable(line.text)) break
            requestLineIndex++
        }
        if (requestLineIndex == lines.size) {
            return RequestParseResult.Failure("No HTTP request in this section.", segment.rangeStart)
        }

        val requestLine = lines[requestLineIndex]
        val match = requestLinePattern.matchEntire(requestLine.text)
            ?: return RequestParseResult.Failure("Expected METHOD URL [HTTP/1.1].", requestLine.start)
        val method = match.groupValues[1]
        val url = match.groupValues[2]
        val version = match.groupValues.getOrNull(3).orEmpty()

        if (method.uppercase(Locale.ROOT) in specialMethods) {
            return RequestParseResult.Failure("$method requests are not supported yet.", requestLine.start)
        }
        if (version.isNotEmpty() && version != "HTTP/1.1") {
            return RequestParseResult.Failure("Only HTTP/1.1 is supported in this version.", requestLine.start)
        }
        val hasVariables = variablePattern.containsMatchIn(url)
        val uriCandidate = variablePattern.replace(url, "placeholder")
        val uri = runCatching { URI(uriCandidate) }.getOrNull()
        if (!hasVariables && (uri == null || uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") || uri.host.isNullOrBlank())) {
            return RequestParseResult.Failure("Use an absolute http:// or https:// URL.", requestLine.start)
        }

        val headers = mutableListOf<HttpHeader>()
        var bodyStart: Int? = null
        var index = requestLineIndex + 1
        while (index < lines.size) {
            val line = lines[index]
            if (line.text.isBlank()) {
                bodyStart = line.end
                break
            }
            if (isComment(line.text)) {
                collectAssertion(line)?.let { return it }
                index++
                continue
            }
            val colon = line.text.indexOf(':')
            if (colon <= 0) {
                return RequestParseResult.Failure("Expected a header in 'Name: value' format.", line.start)
            }
            val name = line.text.substring(0, colon)
            if (!name.all(::isTokenCharacter)) {
                return RequestParseResult.Failure("Invalid HTTP header name.", line.start)
            }
            val value = line.text.substring(colon + 1).trimStart(' ', '\t')
            headers += HttpHeader(name, value)
            index++
        }

        val handler = when (val parsed = parseResponseHandler(source, lines, bodyStart, segment.rangeEnd)) {
            HandlerParseResult.None -> null
            is HandlerParseResult.Success -> parsed.handler
            is HandlerParseResult.Failure -> return RequestParseResult.Failure(parsed.message, parsed.offset)
        }
        val bodyEnd = handler?.bodyEndOffset ?: segment.rangeEnd
        val body = bodyStart?.let { source.substring(it, bodyEnd) }
        return RequestParseResult.Success(
            HttpRequest(
                name = segment.name,
                method = method,
                url = url,
                httpVersion = version.ifEmpty { null },
                headers = headers,
                body = body,
                bodyStartOffset = bodyStart,
                sourceStart = segment.rangeStart,
                sourceEnd = segment.rangeEnd,
                assertions = assertions,
                responseHandler = handler?.source,
                responseHandlerStartOffset = handler?.sourceOffset
            )
        )
    }

    private fun parseResponseHandler(
        source: String,
        lines: List<SourceLine>,
        bodyStart: Int?,
        segmentEnd: Int
    ): HandlerParseResult {
        if (bodyStart == null) return HandlerParseResult.None
        val openingIndex = lines.indexOfFirst { it.start >= bodyStart && responseHandlerStartPattern.containsMatchIn(it.text) }
        if (openingIndex < 0) return HandlerParseResult.None
        val openingLine = lines[openingIndex]
        val openingMatch = responseHandlerStartPattern.find(openingLine.text)!!
        val sourceOffset = openingLine.start + openingMatch.range.last + 1
        val openingLineClose = openingLine.text.lastIndexOf("%}")
            .takeIf { it >= openingMatch.range.last + 1 && openingLine.text.substring(it + 2).isBlank() }
        val closingLineIndex = if (openingLineClose != null) {
            openingIndex
        } else {
            (openingIndex + 1 until lines.size).firstOrNull { lines[it].text.trim() == "%}" }
                ?: return HandlerParseResult.Failure("Unterminated response handler; expected '%}'.", openingLine.start)
        }
        val closingLine = lines[closingLineIndex]
        val closingOffset = if (closingLineIndex == openingIndex) {
            openingLine.start + openingLineClose!!
        } else {
            closingLine.start + closingLine.text.indexOf("%}")
        }
        val handlerEndOffset = closingOffset + 2
        val inlineTrailingContent = source.substring(handlerEndOffset, closingLine.start + closingLine.text.length)
        if (inlineTrailingContent.isNotBlank()) {
            return HandlerParseResult.Failure("Unexpected content after response handler closing delimiter.", handlerEndOffset)
        }
        val trailingLines = lines.filter { it.start >= closingLine.end && it.start < segmentEnd }
        for (line in trailingLines) {
            if (responseHandlerStartPattern.containsMatchIn(line.text)) {
                return HandlerParseResult.Failure("Only one response handler is allowed per request.", line.start)
            }
            if (!line.text.isBlank() && !isComment(line.text)) {
                return HandlerParseResult.Failure("Unexpected content after response handler.", line.start)
            }
        }
        val previousLine = lines.getOrNull(openingIndex - 1)
        val bodyEndOffset = if (previousLine != null && previousLine.start >= bodyStart && previousLine.text.isBlank()) {
            previousLine.start
        } else {
            openingLine.start
        }
        val handlerSource = source.substring(sourceOffset, closingOffset)
        return HandlerParseResult.Success(ParsedResponseHandler(handlerSource, sourceOffset, bodyEndOffset))
    }

    private fun segments(source: String): List<Segment> {
        val lines = lines(source, 0, source.length)
        val result = mutableListOf<Segment>()
        var rangeStart = 0
        var contentStart = 0
        var name: String? = null
        for (line in lines) {
            val match = separatorPattern.matchEntire(line.text) ?: continue
            if (hasRequestContent(source, contentStart, line.start)) {
                result += Segment(name, rangeStart, contentStart, line.start)
            }
            rangeStart = line.start
            contentStart = line.end
            name = match.groupValues.getOrNull(1)?.trim()?.takeIf(String::isNotEmpty)
        }
        if (hasRequestContent(source, contentStart, source.length)) {
            result += Segment(name, rangeStart, contentStart, source.length)
        }
        return result
    }

    private fun hasRequestContent(source: String, start: Int, end: Int) =
        lines(source, start, end).any { !isIgnorable(it.text) }

    private fun lines(source: String, start: Int, end: Int): List<SourceLine> {
        if (start >= end) return emptyList()
        val result = mutableListOf<SourceLine>()
        var lineStart = start
        while (lineStart < end) {
            var lineEnd = lineStart
            while (lineEnd < end && source[lineEnd] != '\n') lineEnd++
            val contentEnd = if (lineEnd > lineStart && source[lineEnd - 1] == '\r') lineEnd - 1 else lineEnd
            val nextStart = if (lineEnd < end) lineEnd + 1 else lineEnd
            result += SourceLine(source.substring(lineStart, contentEnd), lineStart, nextStart)
            lineStart = nextStart
        }
        return result
    }

    private fun isIgnorable(line: String) = line.isBlank() || isComment(line) || fileVariablePattern.matches(line)

    private fun isComment(line: String): Boolean {
        val trimmed = line.trimStart()
        return trimmed.startsWith('#') || trimmed.startsWith("//")
    }

    private fun isTokenCharacter(character: Char) =
        character.isLetterOrDigit() || character in "!#$%&'*+-.^_`|~"

    private data class Segment(
        val name: String?,
        val rangeStart: Int,
        val contentStart: Int,
        val rangeEnd: Int
    )

    private data class SourceLine(val text: String, val start: Int, val end: Int)

    private data class ParsedResponseHandler(val source: String, val sourceOffset: Int, val bodyEndOffset: Int)

    private sealed interface HandlerParseResult {
        data object None : HandlerParseResult
        data class Success(val handler: ParsedResponseHandler) : HandlerParseResult
        data class Failure(val message: String, val offset: Int) : HandlerParseResult
    }
}
