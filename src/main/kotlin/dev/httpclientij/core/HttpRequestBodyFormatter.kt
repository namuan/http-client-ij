package dev.httpclientij.core

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.StringReader
import java.io.StringWriter
import java.util.Locale

sealed interface HttpBodyFormatResult {
    data class Formatted(val startOffset: Int, val endOffset: Int, val body: String) : HttpBodyFormatResult
    data class Failure(val message: String) : HttpBodyFormatResult
}

object HttpRequestBodyFormatter {
    fun formatAt(source: String, offset: Int): HttpBodyFormatResult {
        val request = (HttpRequestParser.parseAt(source, offset) as? RequestParseResult.Success)?.request
            ?: return HttpBodyFormatResult.Failure("Place the caret inside a request body with a supported Content-Type.")
        val bodyStart = request.bodyStartOffset
            ?: return HttpBodyFormatResult.Failure("This request has no body to format.")
        if (request.body.isNullOrEmpty() || offset < bodyStart || offset > request.sourceEnd) {
            return HttpBodyFormatResult.Failure("Place the caret inside a request body with a supported Content-Type.")
        }
        return formatRequest(source, request)
    }

    fun formatAll(
        source: String,
        rangeStart: Int = 0,
        rangeEnd: Int = source.length,
        indentUnit: String = "  "
    ): List<HttpBodyFormatResult.Formatted> = HttpRequestParser.parseAll(source).mapNotNull { result ->
        val request = (result as? RequestParseResult.Success)?.request ?: return@mapNotNull null
        val bodyStart = request.bodyStartOffset ?: return@mapNotNull null
        if (request.body.isNullOrEmpty() || bodyStart < rangeStart || request.sourceEnd > rangeEnd) return@mapNotNull null
        formatRequest(source, request, indentUnit) as? HttpBodyFormatResult.Formatted
    }

    private fun formatRequest(source: String, request: HttpRequest, indentUnit: String = "  "): HttpBodyFormatResult {
        val bodyStart = request.bodyStartOffset
            ?: return HttpBodyFormatResult.Failure("This request has no body to format.")
        if (request.body.isNullOrEmpty()) return HttpBodyFormatResult.Failure("This request has no body to format.")
        val contentType = request.headers.lastOrNull { it.name.equals("Content-Type", ignoreCase = true) }
            ?.value
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
        if (contentType != "application/json" && contentType?.endsWith("+json") != true) {
            return HttpBodyFormatResult.Failure("No request body formatter is available for this Content-Type.")
        }
        val body = source.substring(bodyStart, request.sourceEnd)
        val pretty = try {
            prettyPrintJson(body, indentUnit)
        } catch (_: Exception) {
            return HttpBodyFormatResult.Failure("The request body is not valid JSON; it was left unchanged.")
        }
        val newline = when {
            "\r\n" in body -> "\r\n"
            '\r' in body -> "\r"
            else -> "\n"
        }
        val trailingBreaks = body.takeLastWhile { it == '\r' || it == '\n' }
        val trailingBreakCount = Regex("\\r\\n|\\r|\\n").findAll(trailingBreaks).count()
        val formatted = pretty.replace("\n", newline) + newline.repeat(trailingBreakCount)
        return HttpBodyFormatResult.Formatted(bodyStart, request.sourceEnd, formatted)
    }

    private fun prettyPrintJson(source: String, indentUnit: String): String {
        val reader = JsonReader(StringReader(source))
        val output = StringWriter()
        val writer = JsonWriter(output).apply {
            setIndent(indentUnit)
            setSerializeNulls(true)
            setHtmlSafe(false)
        }
        copyJsonValue(reader, writer)
        if (reader.peek() != JsonToken.END_DOCUMENT) throw IllegalArgumentException()
        writer.close()
        return output.toString()
    }

    private fun copyJsonValue(reader: JsonReader, writer: JsonWriter) {
        when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                writer.beginArray()
                while (reader.hasNext()) copyJsonValue(reader, writer)
                reader.endArray()
                writer.endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                writer.beginObject()
                while (reader.hasNext()) {
                    writer.name(reader.nextName())
                    copyJsonValue(reader, writer)
                }
                reader.endObject()
                writer.endObject()
            }
            JsonToken.STRING -> writer.value(reader.nextString())
            JsonToken.NUMBER -> writer.jsonValue(reader.nextString())
            JsonToken.BOOLEAN -> writer.value(reader.nextBoolean())
            JsonToken.NULL -> {
                reader.nextNull()
                writer.nullValue()
            }
            else -> throw IllegalArgumentException()
        }
    }
}
