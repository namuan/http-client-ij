package dev.httpclientij.engine

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class HttpEnvironmentLoaderTest {
    @TempDir
    lateinit var root: Path

    @Test
    fun discoversEnvironmentsAndMergesNearestPublicAndPrivateFiles() {
        val service = Files.createDirectories(root.resolve("service"))
        val request = Files.createFile(service.resolve("requests.http"))
        Files.writeString(
            root.resolve("http-client.env.json"),
            """{"dev":{"host":"public.example.test","port":8080},"qa":{"host":"qa.example.test"}}"""
        )
        Files.writeString(
            service.resolve("http-client.private.env.json"),
            """{"dev":{"host":"private.example.test","token":"secret"}}"""
        )
        val loader = HttpEnvironmentLoader()

        val names = assertIs<EnvironmentLookupResult.Success>(
            loader.availableEnvironments(request.toString(), root.toString())
        ).names
        val variables = assertIs<EnvironmentVariablesResult.Success>(
            loader.loadVariables("dev", request.toString(), root.toString())
        ).variables

        assertEquals(listOf("dev", "qa"), names)
        assertEquals("private.example.test", variables["host"])
        assertEquals("8080", variables["port"])
        assertEquals("secret", variables["token"])
    }

    @Test
    fun listsOnlyScalarNamesFromTheSelectedEnvironment() {
        val request = Files.createFile(root.resolve("requests.http"))
        Files.writeString(
            root.resolve("http-client.env.json"),
            """{"dev":{"host":"public.example.test","shared":"public","onlyPublic":true,"nested":{"key":"value"}},"qa":{"qaOnly":"value"}}"""
        )
        Files.writeString(
            root.resolve("http-client.private.env.json"),
            """{"dev":{"shared":"private","token":"secret"}}"""
        )

        val names = HttpEnvironmentLoader().variableNames("dev", request.toString(), root.toString())

        assertEquals(listOf("host", "onlyPublic", "shared", "token"), names)
    }

    @Test
    fun reportsMalformedEnvironmentJsonWithoutReturningValues() {
        val request = Files.createFile(root.resolve("requests.http"))
        Files.writeString(root.resolve("http-client.env.json"), "not json")

        val result = HttpEnvironmentLoader().availableEnvironments(request.toString(), root.toString())

        assertEquals("Malformed JSON in http-client.env.json.", assertIs<EnvironmentLookupResult.Failure>(result).message)
    }
}
