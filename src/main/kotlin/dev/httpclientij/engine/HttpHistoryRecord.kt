package dev.httpclientij.engine

data class HttpHistoryRecord(
    val schemaVersion: Int = 1,
    val recordedAt: String,
    val request: HttpHistoryRequest,
    val response: HttpHistoryResponse?,
    val error: String?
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
