package dev.httpclientij.language

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class HttpRequestLineCompletionContextTest {
    @Test
    fun detectsMethodCompletionAtRequestLineStart() {
        val source = "GE"
        val context = assertIs<HttpRequestLineCompletionContext.Method>(
            HttpRequestLineCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("GE", context.prefix)
        assertEquals(0, context.replacementStart)
    }

    @Test
    fun detectsUrlCompletionAfterTheMethod() {
        val source = "GET https://api.example.test/v1/us"
        val context = assertIs<HttpRequestLineCompletionContext.Url>(
            HttpRequestLineCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("GET", context.method)
        assertEquals("https://api.example.test/v1/us", context.prefix)
        assertEquals(source.indexOf("https://"), context.replacementStart)
    }

    @Test
    fun detectsQueryParameterNameCompletionWithoutReplacingTheEndpoint() {
        val source = "GET https://api.example.test/users?sea"
        val context = assertIs<HttpRequestLineCompletionContext.Url>(
            HttpRequestLineCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("GET", context.method)
        assertEquals("sea", context.prefix)
        assertEquals(source.indexOf("?sea") + 1, context.replacementStart)
        assertEquals("https://api.example.test/users?sea", context.fullPrefix)
        assertEquals(true, context.queryParameterName)
    }

    @Test
    fun detectsAnEmptyUrlAfterTheMethod() {
        val source = "POST "
        val context = assertIs<HttpRequestLineCompletionContext.Url>(
            HttpRequestLineCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("POST", context.method)
        assertEquals("", context.prefix)
        assertEquals(source.length, context.replacementStart)
    }

    @Test
    fun doesNotOfferRequestLineCompletionInHeadersBodiesOrOtherSections() {
        val header = "GET https://api.example.test/users\nAccept: applic"
        val body = "POST https://api.example.test/users\n\n{\"name\": \"user\"}"
        val laterRequest = "GET https://api.example.test/users\n\nGET https://api.example.test/ord"
        val comment = "# GET https://api.example.test/users"
        val variable = "@host = https://api.example.test\nGET https://{{host}}/users"

        assertNull(HttpRequestLineCompletionContextDetector.detect(header, header.length))
        assertNull(HttpRequestLineCompletionContextDetector.detect(body, body.length))
        assertNull(HttpRequestLineCompletionContextDetector.detect(laterRequest, laterRequest.length))
        assertNull(HttpRequestLineCompletionContextDetector.detect(comment, comment.length))
        assertNull(HttpRequestLineCompletionContextDetector.detect(variable, variable.length))
    }
}
