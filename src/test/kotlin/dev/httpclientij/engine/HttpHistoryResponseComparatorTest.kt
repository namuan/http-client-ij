package dev.httpclientij.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpHistoryResponseComparatorTest {
    @Test
    fun detectsStatusHeaderAndBodyLineDifferences() {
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

        val difference = HttpHistoryResponseComparator.compare(first, second)

        assertTrue(difference.statusChanged)
        assertEquals(setOf("x-request-id"), difference.changedHeaderNames)
        assertEquals(setOf(1), difference.firstChangedBodyLines)
        assertEquals(setOf(1), difference.secondChangedBodyLines)
        assertTrue(difference.hasDifferences)
    }

    @Test
    fun alignsUnchangedBodyLinesAroundAnInsertedLine() {
        val first = sampleRecord(200, "OK", emptyList(), "first\nlast")
        val second = sampleRecord(200, "OK", emptyList(), "first\ninserted\nlast")

        val difference = HttpHistoryResponseComparator.compare(first, second)

        assertTrue(difference.firstChangedBodyLines.isEmpty())
        assertEquals(setOf(1), difference.secondChangedBodyLines)
    }

    @Test
    fun treatsHeaderNamesCaseInsensitivelyAndReportsNoDifferences() {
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

        val difference = HttpHistoryResponseComparator.compare(first, second)

        assertFalse(difference.statusChanged)
        assertTrue(difference.changedHeaderNames.isEmpty())
        assertTrue(difference.firstChangedBodyLines.isEmpty())
        assertTrue(difference.secondChangedBodyLines.isEmpty())
        assertFalse(difference.hasDifferences)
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
