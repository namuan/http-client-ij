package dev.httpclientij.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HttpResponseAssertionsTest {
    @Test
    fun parsesAssertionCommentsIntoRequestMetadata() {
        val source = """### item
# @assert status == 200
# @assert header Content-Type contains application/json
GET https://example.test/items
# @assert json $.items[0].id == 1

{"query":"demo"}
"""

        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAll(source).single()).request

        assertEquals(3, request.assertions.size)
        assertEquals("status == 200", request.assertions[0].expression)
        assertEquals("header Content-Type contains application/json", request.assertions[1].expression)
        assertEquals("json $.items[0].id == 1", request.assertions[2].expression)
        assertEquals("{\"query\":\"demo\"}\n", request.body)
    }

    @Test
    fun rejectsMalformedAssertionsDuringParsing() {
        val source = "### item\n# @assert status 200\nGET https://example.test/items\n"

        val failure = assertIs<RequestParseResult.Failure>(HttpRequestParser.parseAll(source).single())

        assertEquals(source.indexOf("# @assert"), failure.offset)
        assertTrue(failure.message.contains("Expected status assertion"))
    }

    @Test
    fun evaluatesStatusHeaderAndJsonAssertionsDeterministically() {
        val assertions = listOf(
            "status >= 200",
            "header content-type contains application/json",
            "json $.items[0].id == 1",
            "json $.active == true",
            "json $.missing exists",
            "status == 404"
        ).map { assertIs<HttpResponseAssertionParseResult.Success>(HttpResponseAssertionParser.parse(it)).assertion }

        val results = HttpResponseAssertionEvaluator.evaluate(
            assertions,
            HttpResponseAssertionData(
                statusCode = 201,
                headers = listOf(HttpHeader("Content-Type", "application/json; charset=utf-8")),
                body = """{"items":[{"id":1}],"active":true}""",
                bodyTooLarge = false
            )
        )

        assertEquals(listOf(true, true, true, true, false, false), results.map { it.passed })
        assertTrue(results[4].detail.orEmpty().contains("not found"))
        assertTrue(results[5].detail.orEmpty().contains("got 201"))
    }

    @Test
    fun malformedAssertionExpressionsFailParsing() {
        val failure = assertIs<HttpResponseAssertionParseResult.Failure>(
            HttpResponseAssertionParser.parse("json $.id == not-json")
        )

        assertTrue(failure.message.contains("valid JSON literal"))
    }
}
