package dev.httpclientij.core

import com.google.gson.JsonElement
import com.google.gson.JsonParser

internal data class HttpResponseVariableReference(
    val expression: String,
    val requestName: String,
    val source: Source,
    val selector: String
) {
    enum class Source {
        BODY,
        HEADERS
    }
}

internal data class HttpResponseVariableData(
    val headers: List<HttpHeader>,
    val body: String?,
    val bodyTooLarge: Boolean,
    val bodyCaptureFailed: Boolean = false
)

internal sealed interface HttpResponseReferencesResult {
    data class Success(val references: List<HttpResponseVariableReference>) : HttpResponseReferencesResult
    data class Failure(val message: String) : HttpResponseReferencesResult
}

internal sealed interface HttpResponseVariableValueResult {
    data class Success(val value: String) : HttpResponseVariableValueResult
    data class Failure(val message: String) : HttpResponseVariableValueResult
}

internal sealed interface HttpResponseVariableReferenceResult {
    data object NotReference : HttpResponseVariableReferenceResult
    data class Success(val reference: HttpResponseVariableReference) : HttpResponseVariableReferenceResult
    data class Failure(val message: String) : HttpResponseVariableReferenceResult
}

internal object HttpResponseVariableResolver {
    private val placeholderPattern = Regex("\\{\\{([^{}]*)}}")
    private val requestNamePattern = Regex("[A-Za-z0-9_.-]+")
    private val headerNamePattern = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
    private val bodySelectorPattern = Regex("\\$(?:\\.[A-Za-z0-9_-]+|\\[[0-9]+\\])*")

    fun parse(expression: String): HttpResponseVariableReferenceResult {
        val expression = expression.trim()
        val marker = ".response."
        val markerIndex = expression.indexOf(marker)
        if (markerIndex < 0) return HttpResponseVariableReferenceResult.NotReference
        val requestName = expression.substring(0, markerIndex)
        val sourceAndSelector = expression.substring(markerIndex + marker.length)
        if (!sourceAndSelector.startsWith("body.") && !sourceAndSelector.startsWith("headers.")) {
            return HttpResponseVariableReferenceResult.NotReference
        }
        if (!requestNamePattern.matches(requestName)) {
            return HttpResponseVariableReferenceResult.Failure("Invalid response reference: {{$expression}}")
        }
        val sourceSeparator = sourceAndSelector.indexOf('.')
        if (sourceSeparator <= 0) {
            return HttpResponseVariableReferenceResult.Failure("Invalid response reference: {{$expression}}")
        }
        val source = when (sourceAndSelector.substring(0, sourceSeparator)) {
            "body" -> HttpResponseVariableReference.Source.BODY
            "headers" -> HttpResponseVariableReference.Source.HEADERS
            else -> return HttpResponseVariableReferenceResult.Failure("Invalid response reference: {{$expression}}")
        }
        val selector = sourceAndSelector.substring(sourceSeparator + 1)
        val validSelector = when (source) {
            HttpResponseVariableReference.Source.BODY -> bodySelectorPattern.matches(selector)
            HttpResponseVariableReference.Source.HEADERS -> headerNamePattern.matches(selector)
        }
        if (!validSelector) {
            return HttpResponseVariableReferenceResult.Failure("Invalid response selector in {{$expression}}")
        }
        return HttpResponseVariableReferenceResult.Success(
            HttpResponseVariableReference(expression, requestName, source, selector)
        )
    }

    fun references(request: HttpRequest): HttpResponseReferencesResult {
        val references = linkedMapOf<String, HttpResponseVariableReference>()
        val values = buildList {
            add(request.url)
            request.headers.forEach { add(it.value) }
            request.body?.let { add(it) }
        }
        for (value in values) {
            for (match in placeholderPattern.findAll(value)) {
                when (val parsed = parse(match.groupValues[1])) {
                    HttpResponseVariableReferenceResult.NotReference -> Unit
                    is HttpResponseVariableReferenceResult.Failure -> return HttpResponseReferencesResult.Failure(parsed.message)
                    is HttpResponseVariableReferenceResult.Success -> references.putIfAbsent(parsed.reference.expression, parsed.reference)
                }
            }
        }
        return HttpResponseReferencesResult.Success(references.values.toList())
    }

    fun resolve(
        reference: HttpResponseVariableReference,
        data: HttpResponseVariableData
    ): HttpResponseVariableValueResult = when (reference.source) {
        HttpResponseVariableReference.Source.HEADERS -> {
            val value = data.headers.firstOrNull { it.name.equals(reference.selector, true) }?.value
            if (value == null) {
                HttpResponseVariableValueResult.Failure("Response header '${reference.selector}' was not found in '${reference.requestName}'.")
            } else {
                HttpResponseVariableValueResult.Success(value)
            }
        }
        HttpResponseVariableReference.Source.BODY -> resolveBody(reference, data)
    }

    private fun resolveBody(
        reference: HttpResponseVariableReference,
        data: HttpResponseVariableData
    ): HttpResponseVariableValueResult {
        if (data.bodyTooLarge) {
            return HttpResponseVariableValueResult.Failure("Response body from '${reference.requestName}' exceeds the 1 MiB response-variable limit.")
        }
        val body = data.body ?: return HttpResponseVariableValueResult.Failure("Response body from '${reference.requestName}' is unavailable.")
        val root = runCatching { JsonParser.parseString(body) }.getOrNull()
            ?: return HttpResponseVariableValueResult.Failure("Response body from '${reference.requestName}' is not valid JSON.")
        val selected = select(root, reference.selector)
            ?: return HttpResponseVariableValueResult.Failure("Response selector '${reference.selector}' was not found in '${reference.requestName}'.")
        return HttpResponseVariableValueResult.Success(selected.asVariableValue())
    }

    internal fun select(root: JsonElement, selector: String): JsonElement? {
        var current = root
        var index = 1
        while (index < selector.length) {
            when (selector[index]) {
                '.' -> {
                    val start = index + 1
                    var end = start
                    while (end < selector.length && selector[end] != '.' && selector[end] != '[') end++
                    current = current.asJsonObjectOrNull()?.get(selector.substring(start, end)) ?: return null
                    index = end
                }
                '[' -> {
                    val end = selector.indexOf(']', index)
                    val elementIndex = selector.substring(index + 1, end).toIntOrNull() ?: return null
                    current = current.asJsonArrayOrNull()?.takeIf { elementIndex < it.size() }?.get(elementIndex) ?: return null
                    index = end + 1
                }
                else -> return null
            }
        }
        return current
    }

    private fun JsonElement.asJsonObjectOrNull() = if (isJsonObject) asJsonObject else null

    private fun JsonElement.asJsonArrayOrNull() = if (isJsonArray) asJsonArray else null

    private fun JsonElement.asVariableValue(): String = when {
        isJsonNull -> "null"
        isJsonPrimitive && asJsonPrimitive.isString -> asString
        else -> toString()
    }
}
