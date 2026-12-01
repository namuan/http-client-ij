package dev.httpclientij.engine

import dev.httpclientij.core.HttpHeader
import dev.httpclientij.core.HttpRequest
import dev.httpclientij.core.HttpResponseVariableData
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.net.ProxySelector
import java.util.Locale
import java.util.concurrent.TimeUnit

class HttpTransport(
    ideProxySelector: ProxySelector? = null,
    ideProxyAuthenticator: Authenticator? = null,
    connectTimeoutSeconds: Long = DEFAULT_CONNECT_TIMEOUT_SECONDS,
    readTimeoutSeconds: Long = DEFAULT_READ_TIMEOUT_SECONDS,
    callTimeoutSeconds: Long = DEFAULT_CALL_TIMEOUT_SECONDS
) {
    init {
        require(connectTimeoutSeconds > 0)
        require(readTimeoutSeconds > 0)
        require(callTimeoutSeconds > 0)
    }

    private val client = OkHttpClient.Builder()
        .apply {
            ideProxySelector?.let { proxySelector(it) }
            ideProxyAuthenticator?.let { proxyAuthenticator(it) }
        }
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    fun newCall(request: HttpRequest): Call {
        val contentType = request.headers.firstOrNull { it.name.equals("Content-Type", true) }
            ?.value?.toMediaTypeOrNull()
        var body = request.body?.takeIf(String::isNotEmpty)?.toRequestBody(contentType)
        if (body == null && request.method.uppercase(Locale.ROOT) in methodsRequiringBody) {
            body = ByteArray(0).toRequestBody(contentType)
        }
        val builder = Request.Builder().url(request.url)
        request.headers.forEach { builder.addHeader(it.name, it.value) }
        val requestClient = if (request.httpVersion == "HTTP/1.1") {
            client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
        } else {
            client
        }
        return requestClient.newCall(builder.method(request.method, body).build())
    }

    fun requestSnapshot(request: HttpRequest): HttpHistoryRequest {
        val body = request.body?.takeIf(String::isNotEmpty)
        return HttpHistoryRequest(
            name = request.name,
            method = request.method,
            url = request.url,
            httpVersion = request.httpVersion,
            headers = request.headers.map { HttpHistoryHeader(it.name, redactHeader(it.name, it.value)) },
            bodyPreview = body?.take(REQUEST_BODY_PREVIEW_LIMIT),
            bodyTruncated = body != null && body.length > REQUEST_BODY_PREVIEW_LIMIT
        )
    }

    fun formatRequest(request: HttpRequest): String = formatRequest(requestSnapshot(request))

    fun formatRequest(request: HttpHistoryRequest): String = buildString {
        append("REQUEST\n------\n")
        append(request.method).append(' ').append(request.url)
        request.httpVersion?.let { append(' ').append(it) }
        append('\n')
        request.headers.forEach { append(it.name).append(": ").append(it.value).append('\n') }
        request.bodyPreview?.let {
            append('\n').append(it)
            if (request.bodyTruncated) {
                append("\n\n[Request body preview limited to ").append(REQUEST_BODY_PREVIEW_LIMIT).append(" characters]")
            }
        }
    }

    fun responseSnapshot(response: Response, elapsedMillis: Long): HttpHistoryResponse {
        val source = response.body?.source()
        val preview: String
        val truncated: Boolean
        if (source == null) {
            preview = ""
            truncated = false
        } else {
            source.request(PREVIEW_LIMIT + 1L)
            preview = source.buffer.clone().readUtf8(minOf(source.buffer.size, PREVIEW_LIMIT.toLong()))
            truncated = source.buffer.size > PREVIEW_LIMIT
        }
        return HttpHistoryResponse(
            statusCode = response.code,
            statusMessage = response.message,
            elapsedMillis = elapsedMillis,
            headers = response.headers.map { HttpHistoryHeader(it.first, redactHeader(it.first, it.second)) },
            bodyPreview = preview,
            bodyTruncated = truncated
        )
    }

    internal fun responseVariableData(response: Response, includeBody: Boolean): HttpResponseVariableData {
        val headers = response.headers.map { HttpHeader(it.first, it.second) }
        if (!includeBody) return HttpResponseVariableData(headers, null, false)
        val source = response.body?.source() ?: return HttpResponseVariableData(headers, null, false)
        val capturedBody = runCatching {
            source.request(RESPONSE_VARIABLE_BODY_LIMIT + 1L)
            val tooLarge = source.buffer.size > RESPONSE_VARIABLE_BODY_LIMIT
            (if (tooLarge) null else source.buffer.clone().readUtf8()) to tooLarge
        }.getOrElse { return HttpResponseVariableData(headers, null, false, true) }
        return HttpResponseVariableData(headers, capturedBody.first, capturedBody.second)
    }

    fun formatResponse(response: Response, elapsedMillis: Long): String =
        formatResponse(responseSnapshot(response, elapsedMillis))

    fun formatResponse(response: HttpHistoryResponse): String = buildString {
        append("RESPONSE\n------\n")
        append("HTTP ").append(response.statusCode).append(' ').append(response.statusMessage)
        append(" · ").append(response.elapsedMillis).append(" ms\n")
        response.headers.forEach { append(it.name).append(": ").append(it.value).append('\n') }
        append('\n').append(response.bodyPreview)
        if (response.bodyTruncated) {
            append("\n\n[Preview limited to ").append(PREVIEW_LIMIT).append(" bytes]")
        }
    }

    fun dispose() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun redactHeader(name: String, value: String): String {
        val normalized = name.lowercase(Locale.ROOT)
        return if (sensitiveHeaderMarkers.any(normalized::contains)) "[REDACTED]" else value
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_SECONDS = 10L
        const val DEFAULT_READ_TIMEOUT_SECONDS = 30L
        const val DEFAULT_CALL_TIMEOUT_SECONDS = 60L
        private const val PREVIEW_LIMIT = 4096
        private const val REQUEST_BODY_PREVIEW_LIMIT = 4096
        private const val RESPONSE_VARIABLE_BODY_LIMIT = 1_048_576L
        private val sensitiveHeaderMarkers = listOf("authorization", "cookie", "token", "secret", "password", "api-key", "api_key", "apikey", "credential")
        private val methodsRequiringBody = setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")
    }
}
