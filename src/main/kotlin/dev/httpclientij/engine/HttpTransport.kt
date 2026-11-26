package dev.httpclientij.engine

import dev.httpclientij.core.HttpRequest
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
    ideProxyAuthenticator: Authenticator? = null
) {
    private val client = OkHttpClient.Builder()
        .apply {
            ideProxySelector?.let { proxySelector(it) }
            ideProxyAuthenticator?.let { proxyAuthenticator(it) }
        }
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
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

    fun formatResponse(response: Response, elapsedMillis: Long): String {
        val source = response.body?.source()
        val preview = if (source == null) "" else {
            source.request(PREVIEW_LIMIT + 1L)
            source.buffer.clone().readUtf8(minOf(source.buffer.size, PREVIEW_LIMIT.toLong()))
        }
        return buildString {
            append("HTTP ").append(response.code).append(' ').append(response.message)
            append(" · ").append(elapsedMillis).append(" ms\n")
            for (index in 0 until response.headers.size) {
                append(response.headers.name(index)).append(": ")
                    .append(response.headers.value(index)).append('\n')
            }
            append('\n').append(preview)
            if (source?.buffer?.size?.let { it > PREVIEW_LIMIT } == true) {
                append("\n\n[Preview limited to ").append(PREVIEW_LIMIT).append(" bytes]")
            }
        }
    }

    fun dispose() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private companion object {
        const val PREVIEW_LIMIT = 4096
        val methodsRequiringBody = setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")
    }
}
