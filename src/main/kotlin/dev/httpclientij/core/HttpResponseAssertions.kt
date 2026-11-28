package dev.httpclientij.core

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.math.BigDecimal

private fun parseJson(value: String): JsonElement? = runCatching {
    val reader = JsonReader(StringReader(value))
    reader.strictness = Strictness.STRICT
    val parsed = readJsonValue(reader)
    if (reader.peek() != JsonToken.END_DOCUMENT) throw IllegalArgumentException()
    parsed
}.getOrNull()

private fun readJsonValue(reader: JsonReader): JsonElement = when (reader.peek()) {
    JsonToken.BEGIN_ARRAY -> JsonArray().also { array ->
        reader.beginArray()
        while (reader.hasNext()) array.add(readJsonValue(reader))
        reader.endArray()
    }
    JsonToken.BEGIN_OBJECT -> JsonObject().also { objectValue ->
        reader.beginObject()
        while (reader.hasNext()) objectValue.add(reader.nextName(), readJsonValue(reader))
        reader.endObject()
    }
    JsonToken.STRING -> JsonPrimitive(reader.nextString())
    JsonToken.NUMBER -> JsonPrimitive(BigDecimal(reader.nextString()))
    JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
    JsonToken.NULL -> JsonNull.INSTANCE.also { reader.nextNull() }
    else -> throw IllegalArgumentException()
}

sealed interface HttpResponseAssertion {
    val expression: String

    data class Status(
        override val expression: String,
        val operator: Operator,
        val expected: Int
    ) : HttpResponseAssertion

    data class Header(
        override val expression: String,
        val name: String,
        val operator: Operator,
        val expected: String?
    ) : HttpResponseAssertion

    data class Json(
        override val expression: String,
        val selector: String,
        val operator: Operator,
        val expected: JsonElement?
    ) : HttpResponseAssertion

    enum class Operator(val symbol: String) {
        EQUAL("=="),
        NOT_EQUAL("!="),
        GREATER_THAN(">"),
        GREATER_THAN_OR_EQUAL(">="),
        LESS_THAN("<"),
        LESS_THAN_OR_EQUAL("<="),
        CONTAINS("contains"),
        EXISTS("exists")
    }
}

sealed interface HttpResponseAssertionParseResult {
    data class Success(val assertion: HttpResponseAssertion) : HttpResponseAssertionParseResult
    data class Failure(val message: String) : HttpResponseAssertionParseResult
}

data class HttpResponseAssertionResult(
    val expression: String,
    val passed: Boolean,
    val detail: String?
)

internal data class HttpResponseAssertionData(
    val statusCode: Int,
    val headers: List<HttpHeader>,
    val body: String?,
    val bodyTooLarge: Boolean
)

object HttpResponseAssertionParser {
    private val statusPattern = Regex("^status[ \\t]+(==|!=|>=|<=|>|<)[ \\t]+([0-9]{3})$")
    private val headerPattern = Regex("^header[ \\t]+([!#$%&'*+.^_`|~0-9A-Za-z-]+)[ \\t]+(exists|contains|==|!=)(?:[ \\t]+(.+))?$")
    private val jsonPattern = Regex("^json[ \\t]+(\\$(?:\\.[A-Za-z0-9_-]+|\\[[0-9]+\\])*)[ \\t]+(exists|==|!=)(?:[ \\t]+(.+))?$")

    fun expressionFromComment(line: String): String? {
        val trimmed = line.trimStart()
        if (!trimmed.startsWith('#')) return null
        val comment = trimmed.substring(1).trimStart()
        if (comment == "@assert") return ""
        if (!comment.startsWith("@assert")) return null
        if (comment.length > 7 && !comment[7].isWhitespace()) return null
        return comment.substring(7).trim()
    }

    fun parse(expression: String): HttpResponseAssertionParseResult {
        val normalized = expression.trim()
        if (normalized.isEmpty()) return HttpResponseAssertionParseResult.Failure("Expected an assertion after '# @assert'.")
        statusPattern.matchEntire(normalized)?.let { match ->
            val operator = comparisonOperator(match.groupValues[1])
            val expected = match.groupValues[2].toInt()
            if (expected !in 100..599) {
                return HttpResponseAssertionParseResult.Failure("HTTP status assertion must use a status code from 100 to 599.")
            }
            return HttpResponseAssertionParseResult.Success(
                HttpResponseAssertion.Status(normalized, operator, expected)
            )
        }
        if (normalized.startsWith("status")) {
            return HttpResponseAssertionParseResult.Failure("Expected status assertion such as 'status == 200'.")
        }
        headerPattern.matchEntire(normalized)?.let { match ->
            val name = match.groupValues[1]
            val operator = headerOperator(match.groupValues[2])
            val rawExpected = match.groupValues.getOrNull(3)?.takeIf(String::isNotEmpty)
            if (operator == HttpResponseAssertion.Operator.EXISTS) {
                if (rawExpected != null) return HttpResponseAssertionParseResult.Failure("A header 'exists' assertion takes no value.")
            } else if (rawExpected == null) {
                return HttpResponseAssertionParseResult.Failure("Header assertion requires an expected value.")
            }
            val expected = rawExpected?.let {
                when (val value = parseHeaderValue(it)) {
                    is HeaderValueResult.Failure -> return HttpResponseAssertionParseResult.Failure(value.message)
                    is HeaderValueResult.Success -> value.value
                }
            }
            return HttpResponseAssertionParseResult.Success(
                HttpResponseAssertion.Header(normalized, name, operator, expected)
            )
        }
        if (normalized.startsWith("header")) {
            return HttpResponseAssertionParseResult.Failure("Expected header assertion such as 'header Content-Type contains application/json'.")
        }
        jsonPattern.matchEntire(normalized)?.let { match ->
            val selector = match.groupValues[1]
            val operator = jsonOperator(match.groupValues[2])
            val rawExpected = match.groupValues.getOrNull(3)?.takeIf(String::isNotEmpty)
            if (operator == HttpResponseAssertion.Operator.EXISTS) {
                if (rawExpected != null) return HttpResponseAssertionParseResult.Failure("A JSON 'exists' assertion takes no value.")
            } else if (rawExpected == null) {
                return HttpResponseAssertionParseResult.Failure("JSON assertion requires a JSON literal value.")
            }
            val expected = rawExpected?.let {
                parseJson(it)
                    ?: return HttpResponseAssertionParseResult.Failure("JSON assertion expected value must be a valid JSON literal.")
            }
            return HttpResponseAssertionParseResult.Success(
                HttpResponseAssertion.Json(normalized, selector, operator, expected)
            )
        }
        if (normalized.startsWith("json")) {
            return HttpResponseAssertionParseResult.Failure("Expected JSON assertion such as 'json $.id == 1'.")
        }
        return HttpResponseAssertionParseResult.Failure("Unsupported assertion. Use 'status', 'header', or 'json'.")
    }

    private fun parseHeaderValue(raw: String): HeaderValueResult {
        val value = raw.trim()
        if (value.startsWith('"') || value.endsWith('"')) {
            if (!(value.startsWith('"') && value.endsWith('"'))) {
                return HeaderValueResult.Failure("Quoted header assertion values must have matching double quotes.")
            }
            val parsed = parseJson(value)
            if (parsed == null || !parsed.isJsonPrimitive || !parsed.asJsonPrimitive.isString) {
                return HeaderValueResult.Failure("Quoted header assertion values must be valid JSON strings.")
            }
            return HeaderValueResult.Success(parsed.asString)
        }
        return HeaderValueResult.Success(value)
    }

    private fun comparisonOperator(value: String) = when (value) {
        "==" -> HttpResponseAssertion.Operator.EQUAL
        "!=" -> HttpResponseAssertion.Operator.NOT_EQUAL
        ">" -> HttpResponseAssertion.Operator.GREATER_THAN
        ">=" -> HttpResponseAssertion.Operator.GREATER_THAN_OR_EQUAL
        "<" -> HttpResponseAssertion.Operator.LESS_THAN
        else -> HttpResponseAssertion.Operator.LESS_THAN_OR_EQUAL
    }

    private fun headerOperator(value: String) = when (value) {
        "==" -> HttpResponseAssertion.Operator.EQUAL
        "!=" -> HttpResponseAssertion.Operator.NOT_EQUAL
        "contains" -> HttpResponseAssertion.Operator.CONTAINS
        else -> HttpResponseAssertion.Operator.EXISTS
    }

    private fun jsonOperator(value: String) = when (value) {
        "==" -> HttpResponseAssertion.Operator.EQUAL
        "!=" -> HttpResponseAssertion.Operator.NOT_EQUAL
        else -> HttpResponseAssertion.Operator.EXISTS
    }

    private sealed interface HeaderValueResult {
        data class Success(val value: String) : HeaderValueResult
        data class Failure(val message: String) : HeaderValueResult
    }
}

internal object HttpResponseAssertionEvaluator {
    fun evaluate(
        assertions: List<HttpResponseAssertion>,
        response: HttpResponseAssertionData
    ): List<HttpResponseAssertionResult> = assertions.map { assertion ->
        when (assertion) {
            is HttpResponseAssertion.Status -> evaluateStatus(assertion, response.statusCode)
            is HttpResponseAssertion.Header -> evaluateHeader(assertion, response.headers)
            is HttpResponseAssertion.Json -> evaluateJson(assertion, response)
        }
    }

    private fun evaluateStatus(
        assertion: HttpResponseAssertion.Status,
        statusCode: Int
    ): HttpResponseAssertionResult {
        val passed = when (assertion.operator) {
            HttpResponseAssertion.Operator.EQUAL -> statusCode == assertion.expected
            HttpResponseAssertion.Operator.NOT_EQUAL -> statusCode != assertion.expected
            HttpResponseAssertion.Operator.GREATER_THAN -> statusCode > assertion.expected
            HttpResponseAssertion.Operator.GREATER_THAN_OR_EQUAL -> statusCode >= assertion.expected
            HttpResponseAssertion.Operator.LESS_THAN -> statusCode < assertion.expected
            HttpResponseAssertion.Operator.LESS_THAN_OR_EQUAL -> statusCode <= assertion.expected
            else -> false
        }
        return HttpResponseAssertionResult(
            assertion.expression,
            passed,
            if (passed) null else "Expected status ${assertion.operator.symbol} ${assertion.expected}, got $statusCode."
        )
    }

    private fun evaluateHeader(
        assertion: HttpResponseAssertion.Header,
        headers: List<HttpHeader>
    ): HttpResponseAssertionResult {
        val actual = headers.firstOrNull { it.name.equals(assertion.name, true) }?.value
        val passed = when (assertion.operator) {
            HttpResponseAssertion.Operator.EXISTS -> actual != null
            HttpResponseAssertion.Operator.EQUAL -> actual == assertion.expected
            HttpResponseAssertion.Operator.NOT_EQUAL -> actual != null && actual != assertion.expected
            HttpResponseAssertion.Operator.CONTAINS -> actual?.contains(assertion.expected.orEmpty()) == true
            else -> false
        }
        val detail = when {
            passed -> null
            actual == null -> "Response header '${assertion.name}' was not present."
            else -> "Response header '${assertion.name}' did not satisfy the assertion."
        }
        return HttpResponseAssertionResult(assertion.expression, passed, detail)
    }

    private fun evaluateJson(
        assertion: HttpResponseAssertion.Json,
        response: HttpResponseAssertionData
    ): HttpResponseAssertionResult {
        if (response.bodyTooLarge) {
            return HttpResponseAssertionResult(assertion.expression, false, "Response body exceeds the 1 MiB assertion limit.")
        }
        val body = response.body
            ?: return HttpResponseAssertionResult(assertion.expression, false, "Response body was unavailable.")
        val root = parseJson(body)
            ?: return HttpResponseAssertionResult(assertion.expression, false, "Response body was not valid JSON.")
        val actual = HttpResponseVariableResolver.select(root, assertion.selector)
            ?: return HttpResponseAssertionResult(assertion.expression, false, "JSON selector '${assertion.selector}' was not found.")
        val passed = when (assertion.operator) {
            HttpResponseAssertion.Operator.EXISTS -> true
            HttpResponseAssertion.Operator.EQUAL -> actual == assertion.expected
            HttpResponseAssertion.Operator.NOT_EQUAL -> actual != assertion.expected
            else -> false
        }
        val detail = if (passed) null else "JSON selector '${assertion.selector}' did not match the expected value."
        return HttpResponseAssertionResult(assertion.expression, passed, detail)
    }
}
