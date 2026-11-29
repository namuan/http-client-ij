package dev.httpclientij.engine

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

class HttpHistoryResponseComparatorTest {
    @Test
    fun comparesStatusHeadersAndBodyLines() {
        val first = sampleRecord(
            statusCode = 200,
            statusMessage = "OK",
            headers = listOf(HttpHistoryHeader("Content-Type", "application/json")),
            body = "{\n  \"name\": \"old\"\n}"
        )
        val second = sampleRecord(
            statusCode = 201,
            statusMessage = "Created",
            headers = listOf(
                HttpHistoryHeader("content-type", "application/json"),
                HttpHistoryHeader("X-Request-Id", "abc")
            ),
            body = "{\n  \"name\": \"new\"\n}"
        )

        val result = HttpHistoryResponseComparator.compare(first, second)

        assertContains(result, "FIRST: HTTP 200 OK")
        assertContains(result, "SECOND: HTTP 201 Created")
        assertContains(result, "+ X-Request-Id: abc")
        assertContains(result, "-   \"name\": \"old\"")
        assertContains(result, "+   \"name\": \"new\"")
    }

    @Test
    fun treatsHeaderNamesCaseInsensitivelyAndReportsUnchangedBodies() {
        val first = sampleRecord(
            statusCode = 200,
            statusMessage = "OK",
            headers = listOf(HttpHistoryHeader("Content-Type", "application/json")),
            body = "{\"id\":1}"
        )
        val second = sampleRecord(
            statusCode = 200,
            statusMessage = "OK",
            headers = listOf(HttpHistoryHeader("content-type", "application/json")),
            body = "{\"id\":1}"
        )

        val result = HttpHistoryResponseComparator.compare(first, second)

        assertContains(result, "Unchanged: HTTP 200 OK")
        assertContains(result, "No header differences.")
        assertContains(result, "No body differences.")
        assertFalse(result.contains("~ Content-Type"))
    }

    private fun sampleRecord(
        statusCode: Int,
        statusMessage: String,
        headers: List<HttpHistoryHeader>,
        body: String
    ) = HttpHistoryRecord(
        recordedAt = "2026-01-02T03:04:05Z",
        request = HttpHistoryRequest(
            name = "get item",
            method = "GET",
            url = "https://example.test/items/1",
            httpVersion = null,
            headers = emptyList(),
            bodyPreview = null,
            bodyTruncated = false
        ),
        response = HttpHistoryResponse(
            statusCode = statusCode,
            statusMessage = statusMessage,
            elapsedMillis = 10,
            headers = headers,
            bodyPreview = body,
            bodyTruncated = false
        ),
        error = null
    )
}
