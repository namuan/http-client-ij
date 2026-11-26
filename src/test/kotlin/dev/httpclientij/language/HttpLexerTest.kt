package dev.httpclientij.language

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HttpLexerTest {
    @Test
    fun separatesNamedRequestsAndPreservesSourceRanges() {
        val source = "GET https://example.test\n\n### second request\nPOST https://example.test\n"
        val lexer = HttpLexer()
        lexer.start(source)

        val tokens = mutableListOf<Triple<String, Int, Int>>()
        while (lexer.tokenType != null) {
            tokens += Triple(lexer.tokenType.toString(), lexer.tokenStart, lexer.tokenEnd)
            lexer.advance()
        }

        assertEquals(
            listOf("HTTP_LINE", "HTTP_LINE", "HTTP_REQUEST_SEPARATOR", "HTTP_LINE"),
            tokens.map { it.first }
        )
        assertEquals(
            listOf(
                0 to source.indexOf('\n') + 1,
                source.indexOf('\n') + 1 to source.indexOf('\n', source.indexOf('\n') + 1) + 1,
                source.indexOf("###") to source.lastIndexOf("POST"),
                source.lastIndexOf("POST") to source.length
            ),
            tokens.map { it.second to it.third }
        )

        lexer.start("GET")
        assertEquals(0, lexer.tokenStart)
        assertEquals(3, lexer.tokenEnd)
    }
}
