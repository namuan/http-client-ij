package dev.httpclientij.language

import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.RequestParseResult

internal data class HttpGraphQlCompletionContext(
    val prefix: String,
    val replacementStart: Int
)

internal object HttpGraphQlCompletionContextDetector {
    private val operationPrefixPattern = Regex("[A-Za-z]*")

    fun detect(source: String, offset: Int): HttpGraphQlCompletionContext? {
        if (offset < 0 || offset > source.length) return null
        val request = (HttpRequestParser.parseAt(source, offset) as? RequestParseResult.Success)?.request ?: return null
        if (!request.method.equals("GRAPHQL", ignoreCase = true)) return null
        val bodyStart = request.bodyStartOffset ?: return null
        if (offset < bodyStart) return null
        val lineStart = source.lastIndexOf('\n', offset - 1).let { it + 1 }
        val linePrefix = source.substring(lineStart, offset).removeSuffix("\r")
        val prefix = linePrefix.trimStart()
        if (prefix.startsWith('#') || !operationPrefixPattern.matches(prefix)) return null
        return HttpGraphQlCompletionContext(prefix, lineStart + linePrefix.length - prefix.length)
    }
}
