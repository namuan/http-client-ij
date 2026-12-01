package dev.httpclientij.language

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal object OpenApiRequestGenerator {
    private val pathParameterPattern = Regex("\\{([^{}]+)}")

    fun insertionAt(source: String, offset: Int, request: String): String {
        val before = source.substring(0, offset)
        val after = source.substring(offset)
        val prefix = when {
            before.isEmpty() || before.endsWith("\n\n") -> ""
            before.endsWith('\n') -> "\n"
            else -> "\n\n"
        }
        val suffix = when {
            after.isEmpty() || after.startsWith("\n\n") -> ""
            after.startsWith('\n') -> "\n"
            else -> "\n\n"
        }
        return "$prefix$request$suffix"
    }

    fun generate(operation: OpenApiOperation): String {
        val server = operation.servers.firstOrNull()?.trimEnd('/').orEmpty()
        val baseUrl = when {
            server.startsWith("http://", true) || server.startsWith("https://", true) -> server
            server.startsWith('/') -> "http://localhost${server.removeSuffix("/")}"
            else -> "http://localhost"
        }
        val path = pathParameterPattern.replace(operation.path) { match ->
            val parameterName = match.groupValues[1]
            val value = operation.parameters.firstOrNull {
                it.location == "path" && it.name == parameterName
            }?.sampleValue ?: "value"
            encodePath(value)
        }
        val queryParameters = operation.parameters.filter { it.location == "query" }
        val query = queryParameters.joinToString("&") {
            "${encodeQuery(it.name)}=${encodeQuery(it.sampleValue)}"
        }
        val url = baseUrl + path + if (query.isEmpty()) "" else "?$query"
        val headers = operation.parameters.filter { it.location == "header" }.map {
            "${it.name}: ${it.sampleValue}"
        }.toMutableList()
        operation.requestBodyContentType?.let { contentType ->
            if (headers.none { it.substringBefore(':').equals("Content-Type", true) }) {
                headers += "Content-Type: $contentType"
            }
        }
        val body = operation.requestBodyExample
        return buildString {
            append("### ${operation.method} ${operation.path}\n")
            append("${operation.method} $url")
            if (headers.isNotEmpty()) append("\n${headers.joinToString("\n")}")
            if (body != null) append("\n\n$body")
        }
    }

    private fun encodePath(value: String): String = encodeQuery(value).replace("+", "%20")

    private fun encodeQuery(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)
}
