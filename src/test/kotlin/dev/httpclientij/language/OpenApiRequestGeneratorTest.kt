package dev.httpclientij.language

import kotlin.test.Test
import kotlin.test.assertEquals

class OpenApiRequestGeneratorTest {
    @Test
    fun generatesRequestWithSampleParametersHeadersAndBody() {
        val operation = OpenApiOperation(
            method = "POST",
            path = "/users/{userId}",
            servers = listOf("https://api.example.test/v1"),
            parameters = listOf(
                OpenApiParameter("userId", "path", true, emptyList(), "42"),
                OpenApiParameter("expand", "query", false, listOf("roles", "teams"), "roles"),
                OpenApiParameter("search", "query", false, emptyList(), "alice smith"),
                OpenApiParameter("X-Tenant", "header", true, listOf("internal", "external"), "internal")
            ),
            requestBodyContentType = "application/json",
            requestBodyExample = "{\"name\":\"string\"}"
        )

        assertEquals(
            """### POST /users/{userId}
POST https://api.example.test/v1/users/42?expand=roles&search=alice+smith
X-Tenant: internal
Content-Type: application/json

{"name":"string"}""",
            OpenApiRequestGenerator.generate(operation)
        )
    }

    @Test
    fun separatesGeneratedRequestFromExistingFileContent() {
        val request = "GET https://api.example.test/health"
        assertEquals(
            "existing request\n\n$request\n\nnext request",
            "existing request\n" + OpenApiRequestGenerator.insertionAt("existing request\nnext request", "existing request\n".length, request) + "next request"
        )
        assertEquals(request, OpenApiRequestGenerator.insertionAt("", 0, request))
    }

    @Test
    fun usesLocalhostWhenTheSpecHasNoAbsoluteServer() {
        val operation = OpenApiOperation("GET", "/health", listOf("/"))

        assertEquals(
            "### GET /health\nGET http://localhost/health",
            OpenApiRequestGenerator.generate(operation)
        )
    }
}
