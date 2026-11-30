package dev.httpclientij.core

data class HttpHeader(val name: String, val value: String)

data class HttpRequest(
    val name: String?,
    val method: String,
    val url: String,
    val httpVersion: String?,
    val headers: List<HttpHeader>,
    val body: String?,
    val bodyStartOffset: Int?,
    val sourceStart: Int,
    val sourceEnd: Int,
    val assertions: List<HttpResponseAssertion> = emptyList(),
    val responseHandler: String? = null,
    val responseHandlerStartOffset: Int? = null
)

sealed interface RequestParseResult {
    data class Success(val request: HttpRequest) : RequestParseResult
    data class Failure(val message: String, val offset: Int) : RequestParseResult
}
