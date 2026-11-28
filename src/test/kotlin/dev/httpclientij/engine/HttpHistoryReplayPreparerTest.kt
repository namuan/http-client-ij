package dev.httpclientij.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HttpHistoryReplayPreparerTest {
    @Test
    fun preparesResolvedRequestAndOmitsRedactedHeaders() {
        val base = sampleRecord()
        val record = base.copy(
            request = base.request.copy(
                headers = listOf(
                    HttpHistoryHeader("Accept", "application/json"),
                    HttpHistoryHeader("Authorization", "[REDACTED]")
                )
            )
        )

        val prepared = assertIs<HttpHistoryReplayPreparation.Ready>(HttpHistoryReplayPreparer.prepare(record))

        assertEquals(1, prepared.omittedRedactedHeaders)
        assertEquals("https://example.test/items", prepared.request.url)
        assertEquals(listOf("Accept"), prepared.request.headers.map { it.name })
        assertEquals("{\"name\":\"demo\"}", prepared.request.body)
    }

    @Test
    fun rejectsUnresolvedVariablesAndTruncatedBodies() {
        val base = sampleRecord()
        val variableRecord = base.copy(
            request = base.request.copy(url = "https://example.test/items/{{itemId}}")
        )
        val truncatedRecord = base.copy(
            request = base.request.copy(bodyTruncated = true)
        )

        assertTrue(HttpHistoryReplayPreparer.prepare(variableRecord) is HttpHistoryReplayPreparation.Failure)
        assertTrue(HttpHistoryReplayPreparer.prepare(truncatedRecord) is HttpHistoryReplayPreparation.Failure)
    }

    private fun sampleRecord() = HttpHistoryRecord(
        recordedAt = "2026-01-02T03:04:05Z",
        request = HttpHistoryRequest(
            name = "create item",
            method = "POST",
            url = "https://example.test/items",
            httpVersion = null,
            headers = emptyList(),
            bodyPreview = "{\"name\":\"demo\"}",
            bodyTruncated = false
        ),
        response = null,
        error = null
    )
}
