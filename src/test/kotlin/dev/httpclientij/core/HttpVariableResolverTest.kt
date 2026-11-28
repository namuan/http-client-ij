package dev.httpclientij.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HttpVariableResolverTest {
    @Test
    fun listsFileVariableNamesFromEachRequestPreamble() {
        val source = """@host = api.example.test
GET https://{{host}}/
@ignored = request-content
### second
@token = secret
GET https://example.test/
"""

        assertEquals(listOf("host", "token"), HttpVariableResolver.fileVariableNames(source))
    }

    @Test
    fun resolvesEnvironmentAndFileVariablesInRequestParts() {
        val source = """@host = api.example.test
@path = /v1
GET https://{{host}}{{path}}
Authorization: Bearer {{token}}
Content-Type: application/json

{"value":"{{message}}"}
"""
        val fileVariables = assertIs<FileVariableParseResult.Success>(HttpVariableResolver.parseFileVariables(source)).variables
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, source.indexOf("GET"))).request

        val resolved = assertIs<VariableResolutionResult.Success>(
            HttpVariableResolver.resolve(request, mapOf("token" to "secret", "message" to "hello"), fileVariables)
        ).request

        assertEquals("https://api.example.test/v1", resolved.url)
        assertEquals("Bearer secret", resolved.headers.first { it.name == "Authorization" }.value)
        assertEquals("{\"value\":\"hello\"}\n", resolved.body)
    }

    @Test
    fun readsFileVariablesDeclaredAboveLaterRequests() {
        val source = """GET http://example.test/first
### second
GET http://example.test/second
### third
@host = later.example.test
GET http://{{host}}/third
"""
        val variables = assertIs<FileVariableParseResult.Success>(HttpVariableResolver.parseFileVariables(source)).variables
        val third = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAll(source).last()).request

        val resolved = assertIs<VariableResolutionResult.Success>(
            HttpVariableResolver.resolve(third, emptyMap(), variables)
        ).request

        assertEquals("http://later.example.test/third", resolved.url)
    }

    @Test
    fun resolvesVariableContainingTheCompleteUrl() {
        val source = """@url = https://api.example.test/v1
GET {{url}}
"""
        val variables = assertIs<FileVariableParseResult.Success>(HttpVariableResolver.parseFileVariables(source)).variables
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, source.indexOf("GET"))).request

        val resolved = assertIs<VariableResolutionResult.Success>(
            HttpVariableResolver.resolve(request, emptyMap(), variables)
        ).request

        assertEquals("https://api.example.test/v1", resolved.url)
    }

    @Test
    fun fileVariablesOverrideEnvironmentAndCanReferenceOtherVariables() {
        val source = """@host = {{domain}}
@domain = local.example.test
GET https://{{host}}/
"""
        val variables = assertIs<FileVariableParseResult.Success>(HttpVariableResolver.parseFileVariables(source)).variables
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, source.indexOf("GET"))).request

        val resolved = assertIs<VariableResolutionResult.Success>(
            HttpVariableResolver.resolve(request, mapOf("host" to "production.example.test", "domain" to "other.test"), variables)
        ).request

        assertEquals("https://local.example.test/", resolved.url)
    }

    @Test
    fun rejectsUnresolvedVariablesAndCycles() {
        val source = """@a = {{b}}
@b = {{a}}
GET https://{{missing}}/
"""
        val variables = assertIs<FileVariableParseResult.Success>(HttpVariableResolver.parseFileVariables(source)).variables
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, source.indexOf("GET"))).request

        val unresolved = assertIs<VariableResolutionResult.Failure>(HttpVariableResolver.resolve(request, emptyMap(), variables))
        assertTrue(unresolved.message.contains("Unresolved variable"))
        val cycle = assertIs<VariableResolutionResult.Failure>(
            HttpVariableResolver.resolve(request.copy(url = "https://{{a}}/"), emptyMap(), variables)
        )
        assertTrue(cycle.message.contains("Circular variable reference"))
    }

    @Test
    fun rejectsHeaderLineBreakInjection() {
        val source = """GET https://example.test/
X-Value: {{value}}
"""
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, 0)).request

        val result = HttpVariableResolver.resolve(request, mapOf("value" to "safe\r\nInjected: yes"), emptyMap())

        assertTrue(assertIs<VariableResolutionResult.Failure>(result).message.contains("line break in a header"))
    }

    @Test
    fun rejectsDuplicateFileVariables() {
        val source = """@host = one
@host = two
GET https://example.test/
"""
        val result = HttpVariableResolver.parseFileVariables(source)

        assertTrue(assertIs<FileVariableParseResult.Failure>(result).message.contains("Duplicate file variable"))
    }
}
