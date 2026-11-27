package dev.httpclientij.language

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class HttpHeaderCompletionContextTest {
    @Test
    fun detectsHeaderNameCompletionAtAnEmptyHeaderLine() {
        val source = "GET https://example.test/items\nAcc"

        val context = assertIs<HttpHeaderCompletionContext.HeaderName>(
            HttpHeaderCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("Acc", context.prefix)
        assertEquals(true, context.appendDelimiter)
        assertEquals(source.indexOf("Acc"), context.replacementStart)
    }

    @Test
    fun detectsHeaderValueCompletionAfterTheColon() {
        val source = "GET https://example.test/items\nContent-Type: application/"

        val context = assertIs<HttpHeaderCompletionContext.HeaderValue>(
            HttpHeaderCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("Content-Type", context.name)
        assertEquals("application/", context.prefix)
        assertEquals(source.indexOf("application/"), context.replacementStart)
    }

    @Test
    fun offersValuesForAnEmptyHeaderValue() {
        val source = "GET https://example.test/items\nAccept: "

        val context = assertIs<HttpHeaderCompletionContext.HeaderValue>(
            HttpHeaderCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("Accept", context.name)
        assertEquals("", context.prefix)
        assertEquals(source.length, context.replacementStart)
    }

    @Test
    fun doesNotOfferHeaderCompletionInTheRequestBody() {
        val source = "GET https://example.test/items\nContent-Type: application/json\n\nbody"

        assertNull(HttpHeaderCompletionContextDetector.detect(source, source.length))
    }

    @Test
    fun doesNotOfferCompletionInCommentsOrRequestLines() {
        val comment = "GET https://example.test/items\n# note"
        val requestLine = "GET https://example.test/items"

        assertNull(HttpHeaderCompletionContextDetector.detect(comment, comment.length))
        assertNull(HttpHeaderCompletionContextDetector.detect(requestLine, requestLine.length))
    }
}
