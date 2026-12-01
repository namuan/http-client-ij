package dev.httpclientij.cli

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.Executors
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HttpClientCliTest {
    @TempDir
    lateinit var tempDirectory: Path

    @Test
    fun runsRequestFileAndUsesAssertionOutcomeAsExitCode() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        try {
            val successfulFile = tempDirectory.resolve("success.http")
            successfulFile.toFile().writeText(
                "# @assert status == 200\nGET http://127.0.0.1:${server.address.port}/"
            )
            val successfulOutput = ByteArrayOutputStream()
            val successfulError = ByteArrayOutputStream()
            val successfulCode = HttpClientCli.run(
                arrayOf(
                    successfulFile.toString(),
                    "--connect-timeout-seconds", "5",
                    "--read-timeout-seconds", "8",
                    "--call-timeout-seconds", "12"
                ),
                PrintStream(successfulOutput),
                PrintStream(successfulError)
            )

            assertEquals(0, successfulCode)
            assertContains(successfulOutput.toString(), "HTTP 200")
            assertTrue(successfulError.toString().isEmpty())

            val jsonOutput = ByteArrayOutputStream()
            val jsonCode = HttpClientCli.run(
                arrayOf(successfulFile.toString(), "--format", "json"),
                PrintStream(jsonOutput),
                PrintStream(ByteArrayOutputStream())
            )
            val successfulJson = JsonParser.parseString(jsonOutput.toString()).asJsonObject
            assertEquals(0, jsonCode)
            assertEquals(true, successfulJson.get("successful").asBoolean)
            assertEquals(0, successfulJson.get("exitCode").asInt)
            assertContains(successfulJson.get("output").asString, "HTTP 200")

            val failedFile = tempDirectory.resolve("failure.http")
            failedFile.toFile().writeText(
                "# @assert status == 201\nGET http://127.0.0.1:${server.address.port}/"
            )
            val failedOutput = ByteArrayOutputStream()
            val failedCode = HttpClientCli.run(
                arrayOf(failedFile.toString(), "--format", "json"),
                PrintStream(failedOutput),
                PrintStream(ByteArrayOutputStream())
            )
            val failedJson = JsonParser.parseString(failedOutput.toString()).asJsonObject

            assertEquals(1, failedCode)
            assertEquals(false, failedJson.get("successful").asBoolean)
            assertEquals(1, failedJson.get("exitCode").asInt)
            assertContains(failedJson.get("output").asString, "FAIL status == 201")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun appliesConfiguredTotalCallTimeout() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newSingleThreadExecutor()
        server.executor = executor
        server.createContext("/") { exchange ->
            runCatching { Thread.sleep(1500) }
            runCatching { exchange.sendResponseHeaders(200, -1) }
            exchange.close()
        }
        server.start()
        try {
            val file = tempDirectory.resolve("timeout.http")
            file.toFile().writeText("GET http://127.0.0.1:${server.address.port}/")
            val output = ByteArrayOutputStream()

            val exitCode = HttpClientCli.run(
                arrayOf(file.toString(), "--call-timeout-seconds", "1"),
                PrintStream(output),
                PrintStream(ByteArrayOutputStream())
            )

            assertEquals(1, exitCode)
            assertContains(output.toString(), "Request timed out")
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun rejectsTimeoutsOutsideTheSupportedRange() {
        val error = ByteArrayOutputStream()

        val exitCode = HttpClientCli.run(
            arrayOf("missing.http", "--call-timeout-seconds", "0"),
            PrintStream(ByteArrayOutputStream()),
            PrintStream(error)
        )

        assertEquals(2, exitCode)
        assertContains(error.toString(), "--call-timeout-seconds must be an integer from 1 to 3600.")
    }

    @Test
    fun emitsMachineReadableArgumentErrorsWhenJsonWasRequested() {
        val output = ByteArrayOutputStream()

        val exitCode = HttpClientCli.run(
            arrayOf("--format", "json", "--unknown"),
            PrintStream(output),
            PrintStream(ByteArrayOutputStream())
        )
        val result = JsonParser.parseString(output.toString()).asJsonObject

        assertEquals(2, exitCode)
        assertEquals(false, result.get("successful").asBoolean)
        assertEquals(2, result.get("exitCode").asInt)
        assertContains(result.get("output").asString, "Unknown option: --unknown")
    }

    @Test
    fun rejectsInvalidCommandLineArguments() {
        val error = ByteArrayOutputStream()

        val exitCode = HttpClientCli.run(
            arrayOf("--unknown"),
            PrintStream(ByteArrayOutputStream()),
            PrintStream(error)
        )

        assertEquals(2, exitCode)
        assertContains(error.toString(), "Unknown option: --unknown")
    }
}
