package dev.httpclientij.engine

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.httpclientij.core.HttpHeader
import dev.httpclientij.core.HttpRequest

internal sealed interface HttpGraphQlPreparationResult {
    data class Prepared(val request: HttpRequest) : HttpGraphQlPreparationResult
    data class Failure(val message: String) : HttpGraphQlPreparationResult
}

internal object HttpGraphQlRequestAdapter {
    const val VARIABLES_HEADER = "X-GraphQL-Variables"
    const val OPERATION_NAME_HEADER = "X-GraphQL-Operation-Name"
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    fun prepare(request: HttpRequest): HttpGraphQlPreparationResult {
        if (!request.method.equals("GRAPHQL", ignoreCase = true)) {
            return HttpGraphQlPreparationResult.Prepared(request)
        }
        val variablesHeaders = request.headers.filter { it.name.equals(VARIABLES_HEADER, ignoreCase = true) }
        val operationHeaders = request.headers.filter { it.name.equals(OPERATION_NAME_HEADER, ignoreCase = true) }
        if (variablesHeaders.size > 1 || operationHeaders.size > 1) {
            return HttpGraphQlPreparationResult.Failure("GraphQL request metadata headers may only appear once.")
        }
        val sourceBody = request.body.orEmpty()
        if (sourceBody.isBlank()) return HttpGraphQlPreparationResult.Failure("GraphQL request body must contain a query.")
        val envelope = parseEnvelope(sourceBody)
        val payload = if (envelope != null) {
            if (variablesHeaders.isNotEmpty() || operationHeaders.isNotEmpty()) {
                return HttpGraphQlPreparationResult.Failure("Use either a GraphQL JSON envelope or GraphQL metadata headers, not both.")
            }
            validateEnvelope(envelope) ?: return HttpGraphQlPreparationResult.Failure(
                "GraphQL JSON body must contain a non-empty string query, optional object variables, and optional string operationName."
            )
            envelope.deepCopy()
        } else {
            val variables = variablesHeaders.singleOrNull()?.value?.let(::parseVariables)
            if (variablesHeaders.isNotEmpty() && variables == null) {
                return HttpGraphQlPreparationResult.Failure("$VARIABLES_HEADER must contain a valid JSON object.")
            }
            val operationName = operationHeaders.singleOrNull()?.value?.takeIf(String::isNotBlank)
            if (operationHeaders.isNotEmpty() && operationName == null) {
                return HttpGraphQlPreparationResult.Failure("$OPERATION_NAME_HEADER must not be empty.")
            }
            JsonObject().apply {
                addProperty("query", sourceBody)
                variables?.let { add("variables", it) }
                operationName?.let { addProperty("operationName", it) }
            }
        }
        val headers = request.headers.filterNot { header ->
            header.name.equals(VARIABLES_HEADER, ignoreCase = true) ||
                header.name.equals(OPERATION_NAME_HEADER, ignoreCase = true) ||
                header.name.equals("Content-Type", ignoreCase = true)
        }.toMutableList()
        headers += HttpHeader("Content-Type", "application/json")
        if (headers.none { it.name.equals("Accept", ignoreCase = true) }) {
            headers += HttpHeader("Accept", "application/graphql-response+json, application/json")
        }
        return HttpGraphQlPreparationResult.Prepared(
            request.copy(
                method = "POST",
                headers = headers,
                body = gson.toJson(payload)
            )
        )
    }

    private fun parseEnvelope(source: String): JsonObject? = runCatching {
        JsonParser.parseString(source).takeIf { it.isJsonObject }?.asJsonObject
    }.getOrNull()?.takeIf { it.has("query") }

    private fun validateEnvelope(envelope: JsonObject): Boolean {
        val query = envelope.get("query")
        if (query == null || !query.isJsonPrimitive || !query.asJsonPrimitive.isString || query.asString.isBlank()) return false
        val variables = envelope.get("variables")
        if (variables != null && !variables.isJsonObject) return false
        val operationName = envelope.get("operationName")
        return operationName == null || operationName.isJsonNull ||
            operationName.isJsonPrimitive && operationName.asJsonPrimitive.isString
    }

    private fun parseVariables(source: String): JsonObject? = runCatching {
        JsonParser.parseString(source).takeIf { it.isJsonObject }?.asJsonObject
    }.getOrNull()
}
