package dev.httpclientij.engine

import com.google.gson.JsonParser
import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.RequestParseResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HttpGraphQlRequestAdapterTest {
    @Test
    fun wrapsRawQueryWithVariablesAndOperationNameAsPostJson() {
        val source = """GRAPHQL https://api.example.test/graphql
X-GraphQL-Variables: {"id":"42"}
X-GraphQL-Operation-Name: GetUser

query GetUser(${ '$' }id: ID!) { user(id: ${ '$' }id) { name } }
"""
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, 0)).request

        val prepared = assertIs<HttpGraphQlPreparationResult.Prepared>(HttpGraphQlRequestAdapter.prepare(request)).request
        val payload = JsonParser.parseString(prepared.body).asJsonObject

        assertEquals("POST", prepared.method)
        assertEquals("query GetUser(\$id: ID!) { user(id: \$id) { name } }\n", payload.get("query").asString)
        assertEquals("42", payload.getAsJsonObject("variables").get("id").asString)
        assertEquals("GetUser", payload.get("operationName").asString)
        assertEquals("application/json", prepared.headers.first { it.name.equals("Content-Type", true) }.value)
        assertEquals("application/graphql-response+json, application/json", prepared.headers.first { it.name.equals("Accept", true) }.value)
        assertFalse(prepared.headers.any { it.name.startsWith("X-GraphQL-", ignoreCase = true) })
    }

    @Test
    fun acceptsStandardGraphQlJsonEnvelope() {
        val source = """GRAPHQL https://api.example.test/graphql
Content-Type: application/json

{"query":"query GetUser { user { name } }","variables":{"id":42},"operationName":"GetUser"} 
"""
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, 0)).request

        val prepared = assertIs<HttpGraphQlPreparationResult.Prepared>(HttpGraphQlRequestAdapter.prepare(request)).request
        val payload = JsonParser.parseString(prepared.body).asJsonObject

        assertEquals("query GetUser { user { name } }", payload.get("query").asString)
        assertEquals(42, payload.getAsJsonObject("variables").get("id").asInt)
        assertEquals("GetUser", payload.get("operationName").asString)
        assertEquals("application/json", prepared.headers.first { it.name.equals("Content-Type", true) }.value)
    }

    @Test
    fun rejectsMalformedVariablesAndAmbiguousMetadata() {
        val invalidVariables = """GRAPHQL https://api.example.test/graphql
X-GraphQL-Variables: [1, 2]

query { viewer { id } }
"""
        val ambiguous = """GRAPHQL https://api.example.test/graphql
X-GraphQL-Variables: {}

{"query":"query { viewer { id } }","variables":{}}
"""
        val invalidResult = HttpGraphQlRequestAdapter.prepare(
            assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(invalidVariables, 0)).request
        )
        val ambiguousResult = HttpGraphQlRequestAdapter.prepare(
            assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(ambiguous, 0)).request
        )

        assertTrue(assertIs<HttpGraphQlPreparationResult.Failure>(invalidResult).message.contains("valid JSON object"))
        assertTrue(assertIs<HttpGraphQlPreparationResult.Failure>(ambiguousResult).message.contains("not both"))
    }
}
