package dev.httpclientij.engine

import dev.httpclientij.core.HttpHeader
import dev.httpclientij.core.HttpRequest

sealed interface HttpHistoryReplayPreparation {
    data class Ready(val request: HttpRequest, val omittedRedactedHeaders: Int) : HttpHistoryReplayPreparation
    data class Failure(val message: String) : HttpHistoryReplayPreparation
}

object HttpHistoryReplayPreparer {
    fun prepare(record: HttpHistoryRecord): HttpHistoryReplayPreparation {
        val saved = record.request
        if (saved.bodyTruncated) {
            return HttpHistoryReplayPreparation.Failure("This request body was truncated in history and cannot be replayed safely.")
        }
        val values = listOf(saved.url, saved.bodyPreview.orEmpty()) + saved.headers.map { it.value }
        if (values.any { "{{" in it || "}}" in it }) {
            return HttpHistoryReplayPreparation.Failure(
                "This record contains unresolved variable references. Replay it from its source HTTP file instead."
            )
        }
        val headers = saved.headers.filterNot { it.value == REDACTED_HEADER_VALUE }
        return HttpHistoryReplayPreparation.Ready(
            request = HttpRequest(
                name = saved.name,
                method = saved.method,
                url = saved.url,
                httpVersion = saved.httpVersion,
                headers = headers.map { HttpHeader(it.name, it.value) },
                body = saved.bodyPreview,
                bodyStartOffset = null,
                sourceStart = 0,
                sourceEnd = 0
            ),
            omittedRedactedHeaders = saved.headers.size - headers.size
        )
    }

    private const val REDACTED_HEADER_VALUE = "[REDACTED]"
}
