package dev.httpclientij.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HttpRequestParserTest {
    @Test
    fun parsesNamedRequestHeadersAndExactBodyFromCaret() {
        val source = "### create item\nPOST https://example.test/items HTTP/1.1\nX-Trace: one\nX-Trace: two\nContent-Type: text/plain\n\nline one\nline two\n### fetch item\nGET https://example.test/items/1\n"

        val result = HttpRequestParser.parseAt(source, source.indexOf("line one"))
        val request = assertIs<RequestParseResult.Success>(result).request

        assertEquals("create item", request.name)
        assertEquals("POST", request.method)
        assertEquals("https://example.test/items", request.url)
        assertEquals("HTTP/1.1", request.httpVersion)
        assertEquals(listOf("one", "two"), request.headers.filter { it.name == "X-Trace" }.map { it.value })
        assertEquals("line one\nline two\n", request.body)
        assertEquals(source.indexOf("### create item"), request.sourceStart)
    }

    @Test
    fun selectsSecondRequestAtItsCaret() {
        val source = "GET https://example.test/first\n### second\nDELETE https://example.test/second\n"

        val result = HttpRequestParser.parseAt(source, source.indexOf("DELETE"))
        val request = assertIs<RequestParseResult.Success>(result).request

        assertEquals("second", request.name)
        assertEquals("DELETE", request.method)
        assertEquals("https://example.test/second", request.url)
    }

    @Test
    fun parsesAllRequestsAndIgnoresCommentOnlySections() {
        val source = "# file note\nGET http://example.test/first\n###\n# only a note\n### second\nGET http://example.test/second\n"

        val results = HttpRequestParser.parseAll(source)
        val requests = results.map { assertIs<RequestParseResult.Success>(it).request }

        assertEquals(listOf("http://example.test/first", "http://example.test/second"), requests.map { it.url })
    }

    @Test
    fun reportsLaterMalformedRequestSoRunAllCanPreflight() {
        val source = "GET http://example.test/first\n### second\nGET http://example.test/second\nnot-a-header\n"

        val results = HttpRequestParser.parseAll(source)

        assertIs<RequestParseResult.Success>(results.first())
        assertTrue(assertIs<RequestParseResult.Failure>(results.last()).message.contains("header"))
    }

    @Test
    fun parsesVariableReferencesForResolutionBeforeExecution() {
        val source = "GET https://{{host}}/{{resource}}\n"

        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, 0)).request
        val result = HttpVariableResolver.resolve(request, emptyMap(), emptyMap())

        assertTrue(assertIs<VariableResolutionResult.Failure>(result).message.contains("Unresolved variable"))
    }

    @Test
    fun reportsMalformedHeadersAtTheirSourceOffset() {
        val source = "GET https://example.test/\nnot-a-header\n"

        val result = assertIs<RequestParseResult.Failure>(HttpRequestParser.parseAt(source, 0))

        assertEquals(source.indexOf("not-a-header"), result.offset)
        assertTrue(result.message.contains("header"))
    }
}
