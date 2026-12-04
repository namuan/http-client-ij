package dev.httpclientij.engine

import dev.httpclientij.core.HttpHeader
import dev.httpclientij.core.HttpRequest
import dev.httpclientij.core.HttpResponseVariableData
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.net.ProxySelector
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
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

    internal fun formatLiveRequest(request: HttpRequest, snapshot: HttpHistoryRequest, bodies: HttpLiveBodies): String {
        val body = request.body?.takeIf(String::isNotEmpty) ?: return formatRequest(snapshot)
        val mediaType = request.headers.firstOrNull { it.name.equals("Content-Type", true) }?.value?.toMediaTypeOrNull()
        val rendered = bodies.inline(body, mediaType) ?: bodies.file("Request", ".txt", body.length.toLong()) {
            body.byteInputStream(mediaType?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
        }
        return formatRequest(snapshot.copy(bodyPreview = rendered, bodyTruncated = false))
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

    internal fun formatLiveResponse(response: Response, snapshot: HttpHistoryResponse, bodies: HttpLiveBodies): String {
        val body = response.body ?: return formatResponse(snapshot)
        if (snapshot.bodyPreview.isEmpty() && !snapshot.bodyTruncated) return formatResponse(snapshot)
        val mediaType = body.contentType()
        val source = body.source()
        val encoded = response.header("Content-Encoding")?.equals("identity", ignoreCase = true) == false
        val textMediaType = !encoded && (mediaType == null || mediaType.type == "text" || mediaType.subtype.let {
            it == "json" || it.endsWith("+json") || it == "xml" || it.endsWith("+xml") ||
                it == "javascript" || it == "x-www-form-urlencoded"
        })
        val display = try {
            val inline = if (textMediaType && !source.request(bodies.inlineLimit.toLong() + 1L)) {
                decodeText(source.buffer.snapshot().toByteArray(), mediaType)?.let { bodies.inline(it, mediaType) }
            } else {
                null
            }
            inline ?: bodies.file("Response", if (textMediaType) ".txt" else ".bin", body.contentLength()) {
                source.inputStream()
            }
        } catch (_: java.io.IOException) {
            "[Response body could not be read]"
        }
        return formatResponse(snapshot.copy(bodyPreview = display, bodyTruncated = false))
    }

    private fun decodeText(bytes: ByteArray, mediaType: MediaType?): String? {
        val charset = mediaType?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        val decoded = try {
            charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        return decoded.takeUnless { text -> text.any { it.isISOControl() && it !in "\t\n\r\u000c" } }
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
