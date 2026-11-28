package dev.httpclientij.language

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpenApiSpecLoaderTest {
    @Test
    fun loadsJsonMethodsAndPathsFromConfiguredFiles() {
        val projectRoot = Files.createTempDirectory("http-openapi-json")
        Files.writeString(
            projectRoot.resolve(OpenApiSpecLoader.CONFIG_FILE_NAME),
            """{"specs":["api.json"]}"""
        )
        Files.writeString(
            projectRoot.resolve("api.json"),
            """{"openapi":"3.0.3","servers":[{"url":"https://api.example.test/v1"}],"paths":{"/users":{"get":{},"post":{}},"/orders/{orderId}":{"delete":{}}}}"""
        )

        val operations = OpenApiSpecLoader.load(projectRoot)

        assertEquals(
            setOf("GET /users", "POST /users", "DELETE /orders/{orderId}"),
            operations.map { "${it.method} ${it.path}" }.toSet()
        )
        assertTrue(operations.all { it.servers == listOf("https://api.example.test/v1") })
    }

    @Test
    fun loadsYamlTemplatedPathsAndResolvesServerDefaults() {
        val projectRoot = Files.createTempDirectory("http-openapi-yaml")
        Files.writeString(
            projectRoot.resolve(OpenApiSpecLoader.CONFIG_FILE_NAME),
            """{"specs":["api.yaml"]}"""
        )
        Files.writeString(
            projectRoot.resolve("api.yaml"),
            """
                openapi: 3.1.0
                servers:
                  - url: https://{region}.example.test/api
                    variables:
                      region:
                        default: eu
                paths:
                  /users/{userId}:
                    get:
                      summary: Get a user
            """.trimIndent()
        )

        val operations = OpenApiSpecLoader.load(projectRoot)

        assertEquals(listOf("GET" to "/users/{userId}"), operations.map { it.method to it.path })
        assertEquals(listOf("https://eu.example.test/api"), operations.single().servers)
    }

    @Test
    fun ignoresInvalidAndUnavailableSpecsWithoutBreakingValidOnes() {
        val projectRoot = Files.createTempDirectory("http-openapi-invalid")
        Files.writeString(
            projectRoot.resolve(OpenApiSpecLoader.CONFIG_FILE_NAME),
            """{"specs":["missing.json","invalid.yaml","swagger.json","valid.json"]}"""
        )
        Files.writeString(projectRoot.resolve("invalid.yaml"), "paths: [")
        Files.writeString(projectRoot.resolve("swagger.json"), """{"swagger":"2.0","paths":{"/ignored":{"get":{}}}}""")
        Files.writeString(
            projectRoot.resolve("valid.json"),
            """{"openapi":"3.0.0","paths":{"/valid":{"get":{}}}}"""
        )

        val operations = OpenApiSpecLoader.load(projectRoot)

        assertEquals(listOf("GET" to "/valid"), operations.map { it.method to it.path })
        assertEquals(listOf("/"), operations.single().servers)
    }

    @Test
    fun ignoresMalformedConfiguration() {
        val projectRoot = Files.createTempDirectory("http-openapi-config")
        Files.writeString(projectRoot.resolve(OpenApiSpecLoader.CONFIG_FILE_NAME), "{")

        assertTrue(OpenApiSpecLoader.load(projectRoot).isEmpty())
    }
}
