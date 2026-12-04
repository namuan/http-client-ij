package dev.httpclientij.core

import java.time.Instant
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
    fun resolvesWhitespaceAroundVariableNamesButRejectsWhitespaceInsideNames() {
        val source = """@some-name = resolved
GET https://example.test/{{ some-name }}?left={{some-name }}&right={{ some-name}}
X-Value: {{ some-name }}

{"value":"{{some-name }}"}
"""
        val variables = assertIs<FileVariableParseResult.Success>(HttpVariableResolver.parseFileVariables(source)).variables
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, source.indexOf("GET"))).request

        val resolved = assertIs<VariableResolutionResult.Success>(
            HttpVariableResolver.resolve(request, emptyMap(), variables)
        ).request

        assertEquals("https://example.test/resolved?left=resolved&right=resolved", resolved.url)
        assertEquals("resolved", resolved.headers.single().value)
        assertEquals("{\"value\":\"resolved\"}\n", resolved.body)

        val invalid = request.copy(url = "https://example.test/{{some name}}")
        assertIs<VariableResolutionResult.Failure>(HttpVariableResolver.resolve(invalid, emptyMap(), variables))
    }

    @Test
    fun resolvesDynamicVariablesOncePerRequestExecution() {
        val source = """@requestId = {{${'$'}uuid}}
GET https://example.test/{{requestId}}
X-Request-Id: {{requestId}}
X-Repeated: {{${'$'}uuid}}
X-Repeated-Again: {{${'$'}uuid}}
X-Random-UUID: {{${'$'}random.uuid}}
X-Timestamp: {{${'$'}timestamp}}
X-Iso-Timestamp: {{${'$'}isoTimestamp}}
X-Random-Int: {{${'$'}randomInt}}
X-Integer-Range: {{${'$'}random.integer(100, 500)}}
X-Integer-Default: {{${'$'}random.integer}}
X-Float-Range: {{${'$'}random.float(10.5, 20.3)}}
X-Float-Default: {{${'$'}random.float}}
X-Alphabetic: {{${'$'}random.alphabetic(24)}}
X-Alphanumeric: {{${'$'}random.alphanumeric(24)}}
X-Hexadecimal: {{${'$'}random.hexadecimal(24)}}
X-Email: {{${'$'}random.email}}

{"requestId":"{{requestId}}","repeat":"{{${'$'}uuid}}"}
"""
        val variables = assertIs<FileVariableParseResult.Success>(HttpVariableResolver.parseFileVariables(source)).variables
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, source.indexOf("GET"))).request
        val before = Instant.now().epochSecond

        val resolution = HttpVariableResolver.resolve(request, emptyMap(), variables)
        assertTrue(resolution is VariableResolutionResult.Success, (resolution as? VariableResolutionResult.Failure)?.message)
        val resolved = (resolution as VariableResolutionResult.Success).request
        val headers = resolved.headers.associate { it.name to it.value }
        val requestId = headers.getValue("X-Request-Id")
        val integerRange = headers.getValue("X-Integer-Range").toInt()
        val integerDefault = headers.getValue("X-Integer-Default").toInt()
        val floatRange = headers.getValue("X-Float-Range").toDouble()
        val floatDefault = headers.getValue("X-Float-Default").toDouble()
        val after = Instant.now().epochSecond

        assertTrue(resolved.url.endsWith("/$requestId"))
        assertTrue(resolved.body.orEmpty().contains("\"requestId\":\"$requestId\""))
        assertTrue(resolved.body.orEmpty().contains("\"repeat\":\"$requestId\""))
        assertEquals(headers.getValue("X-Repeated"), headers.getValue("X-Repeated-Again"))
        val uuidPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}")
        assertTrue(uuidPattern.matches(requestId))
        assertTrue(uuidPattern.matches(headers.getValue("X-Random-UUID")))
        assertTrue(headers.getValue("X-Timestamp").toLong() in before..after)
        Instant.parse(headers.getValue("X-Iso-Timestamp"))
        assertTrue(headers.getValue("X-Random-Int").toInt() in 0..1000)
        assertTrue(integerRange in 100 until 500)
        assertTrue(integerDefault in 0 until 1000)
        assertTrue(floatRange >= 10.5 && floatRange < 20.3)
        assertTrue(floatDefault >= 0.0 && floatDefault < 1000.0)
        assertTrue(headers.getValue("X-Alphabetic").matches(Regex("[A-Za-z]{24}")))
        assertTrue(headers.getValue("X-Alphanumeric").matches(Regex("[A-Za-z0-9_]{24}")))
        assertTrue(headers.getValue("X-Hexadecimal").matches(Regex("[0-9a-f]{24}")))
        assertTrue(headers.getValue("X-Email").matches(Regex("[A-Za-z0-9_]+@example\\.com")))

        val nextRequest = assertIs<VariableResolutionResult.Success>(
            HttpVariableResolver.resolve(request, emptyMap(), variables)
        ).request

        assertTrue(nextRequest.headers.first { it.name == "X-Request-Id" }.value != requestId)
    }

    @Test
    fun rejectsUnknownDynamicVariablesAndInvalidParameters() {
        val source = "GET https://example.test/\n"
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, 0)).request
        val expressions = listOf(
            "\$unknown",
            "\$random.integer(5)",
            "\$random.integer(5, 5)",
            "\$random.float(2.0, 1.0)",
            "\$random.alphabetic(0)",
            "\$random.alphanumeric(x)",
            "\$random.hexadecimal(-1)",
            "\$random.hexadecimal(65537)"
        )

        expressions.forEach { expression ->
            val result = HttpVariableResolver.resolve(request.copy(url = "https://example.test/{{$expression}}"), emptyMap(), emptyMap())
            assertTrue(assertIs<VariableResolutionResult.Failure>(result).message.isNotBlank())
        }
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
    fun globalVariablesOverrideEnvironmentAndFileVariablesOverrideGlobalVariables() {
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt("GET https://{{shared}}/", 0)).request
        val environment = mapOf("shared" to "environment.example.test")
        val global = mapOf("shared" to "global.example.test")
        val file = mapOf("shared" to "file.example.test")

        val fileResolved = assertIs<VariableResolutionResult.Success>(
            HttpVariableResolver.resolve(request, environment, file, globalVariables = global)
        ).request
        val globalResolved = assertIs<VariableResolutionResult.Success>(
            HttpVariableResolver.resolve(request, environment, emptyMap(), globalVariables = global)
        ).request
        val environmentResolved = assertIs<VariableResolutionResult.Success>(
            HttpVariableResolver.resolve(request, environment, emptyMap())
        ).request

        assertEquals("https://file.example.test/", fileResolved.url)
        assertEquals("https://global.example.test/", globalResolved.url)
        assertEquals("https://environment.example.test/", environmentResolved.url)
    }

    @Test
    fun defersUnresolvedVariablesOnlyWhenPreflightAllowsHandlerGlobals() {
        val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt("GET {{baseUrl}}/items", 0)).request

        val deferred = HttpVariableResolver.resolve(request, emptyMap(), emptyMap(), allowUnresolvedVariables = true)
        val unresolved = HttpVariableResolver.resolve(request, emptyMap(), emptyMap())

        assertEquals("__deferred_global_value__/items", assertIs<VariableResolutionResult.Success>(deferred).request.url)
        assertTrue(assertIs<VariableResolutionResult.Failure>(unresolved).message.contains("Unresolved variable"))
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
