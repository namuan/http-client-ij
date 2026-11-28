package dev.httpclientij.engine

import dev.httpclientij.core.HttpResponseAssertionResult
import java.nio.file.Path

data class HttpHistoryEntry(val path: Path, val record: HttpHistoryRecord)

data class HttpHistoryRecord(
    val schemaVersion: Int = 2,
    val recordedAt: String,
    val request: HttpHistoryRequest,
    val response: HttpHistoryResponse?,
    val error: String?,
    val assertions: List<HttpResponseAssertionResult> = emptyList()
)

data class HttpHistoryRequest(
    val name: String?,
    val method: String,
    val url: String,
    val httpVersion: String?,
    val headers: List<HttpHistoryHeader>,
    val bodyPreview: String?,
    val bodyTruncated: Boolean
)

data class HttpHistoryResponse(
    val statusCode: Int,
    val statusMessage: String,
    val elapsedMillis: Long,
    val headers: List<HttpHistoryHeader>,
    val bodyPreview: String,
    val bodyTruncated: Boolean
)

data class HttpHistoryHeader(val name: String, val value: String)
