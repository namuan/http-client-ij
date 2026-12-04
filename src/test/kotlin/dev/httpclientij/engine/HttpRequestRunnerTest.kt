package dev.httpclientij.engine

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.RequestParseResult
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class HttpRequestRunnerTest {
    @TempDir
    lateinit var tempDirectory: Path

    @Test
    fun executesRequestsSequentiallyInFileOrder() {
        val receivedPaths = Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedPaths += exchange.requestURI.path
            val body = exchange.requestURI.path.toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = "GET http://127.0.0.1:${server.address.port}/first\n### second\nGET http://127.0.0.1:${server.address.port}/second\n### third\n@base = http://127.0.0.1:${server.address.port}\nGET {{base}}/third\n"
            val result = runner.executeAll(source) {}

            assertEquals(listOf("/first", "/second", "/third"), receivedPaths)
            assertTrue(result.indexOf("Request 1/3") < result.indexOf("Request 2/3"))
            assertTrue(result.indexOf("Request 2/3") < result.indexOf("Request 3/3"))
            assertContains(result, "REQUEST\n------\n")
            assertContains(result, "RESPONSE\n------\nHTTP 200")
            assertContains(result, "/first")
            assertContains(result, "/second")
            val firstRequest = result.indexOf("GET http://127.0.0.1:${server.address.port}/first")
            val firstResponse = result.indexOf("RESPONSE\n------\nHTTP 200")
            val secondRequest = result.indexOf("GET http://127.0.0.1:${server.address.port}/second")
            assertTrue(firstRequest < firstResponse)
            assertTrue(firstResponse < secondRequest)
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun formatsFullLiveBodiesAndKeepsHistoryPreviewsWithoutStoppingRunAll() {
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val payload = "x".repeat(72_000)
        val requestBody = """{"request":"${payload}request-tail","nullable":null}"""
        val responseBody = """{"response":"${payload}response-tail","ok":true}"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            paths += exchange.requestURI.path
            val input = exchange.requestBody.use { it.readAllBytes().decodeToString().trimEnd() }
            val body = if (exchange.requestURI.path == "/first" && input == requestBody) responseBody else "done"
            exchange.responseHeaders.add("Content-Type", if (body == "done") "text/plain" else "application/problem+json")
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        val history = mutableListOf<HttpHistoryRecord>()
        val runner = HttpRequestRunner(historyRecorder = { history.add(it) })
        server.start()
        try {
            val source = """
                POST http://127.0.0.1:${server.address.port}/first
                Content-Type: application/json
                Authorization: Bearer private-test-value

                $requestBody
                ### next
                GET http://127.0.0.1:${server.address.port}/second
            """.trimIndent()
            val result = runner.executeAllDetailed(source, null, null, null) {}

            assertTrue(result.successful)
            assertEquals(listOf("/first", "/second"), paths)
            assertContains(result.output, "\n  \"request\": \"${payload}request-tail\"")
            assertContains(result.output, "\n  \"nullable\": null")
            assertContains(result.output, "\n  \"response\": \"${payload}response-tail\"")
            assertContains(result.output, "Request 2/2")
            assertContains(result.output, "Authorization: [REDACTED]")
            assertFalse(result.output.contains("private-test-value"))
            assertEquals(4096, history.first().request.bodyPreview?.length)
            assertTrue(history.first().request.bodyTruncated)
            assertEquals(4096, history.first().response?.bodyPreview?.length)
            assertTrue(history.first().response?.bodyTruncated == true)
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun savesOversizedAndBinaryBodiesAndRemovesTemporaryFilesAfterNextRun() {
        val large = ("payload".repeat(45_000) + "tail").toByteArray()
        val binary = byteArrayOf(0, 10, -1, 27, -128, 1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.requestBody.use { it.transferTo(java.io.OutputStream.nullOutputStream()) }
            val isBinary = exchange.requestURI.path == "/binary"
            val bytes = if (isBinary) binary else large
            exchange.responseHeaders.add("Content-Type", if (isBinary) "application/octet-stream" else "text/plain")
            exchange.sendResponseHeaders(200, 0) // Exercise streaming with an unknown content length.
            exchange.responseBody.use { it.write(bytes) }
        }
        val runner = HttpRequestRunner(saveLiveBodyFiles = true)
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val source = "POST $base/large\nContent-Type: text/plain\n\n${large.decodeToString()}\n### next\nGET $base/binary"
            val result = runner.executeAllDetailed(source, null, null, null) {}
            val files = Regex("(?m)^\\[(?:Request|Response) body saved to: (.+)]$").findAll(result.output)
                .map { Path.of(it.groupValues[1]) }.toList()

            assertTrue(result.successful)
            assertEquals(3, files.size)
            assertEquals(large.decodeToString(), Files.readString(files[0]).trimEnd())
            assertTrue(large.contentEquals(Files.readAllBytes(files[1])))
            assertTrue(binary.contentEquals(Files.readAllBytes(files[2])))

            val next = "GET $base/binary"
            val nextOutput = runner.executeAt(next, 0) {}
            assertContains(nextOutput, "Response body saved to:")
            assertTrue(files.none { Files.exists(it) })
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun preservesMalformedJsonAndDecodesDeclaredResponseCharset() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/json; charset=iso-8859-1")
            val bytes = "{incomplete café".toByteArray(Charsets.ISO_8859_1)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        val runner = HttpRequestRunner()
        server.start()
        try {
            val result = runner.executeAt("GET http://127.0.0.1:${server.address.port}/", 0) {}
            assertContains(result, "{incomplete café")
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun detailedExecutionReportsAssertionSuccessAndFailure() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val successful = runner.executeAllDetailed(
                "# @assert status == 200\nGET http://127.0.0.1:${server.address.port}/",
                null,
                null,
                null
            ) {}
            val failed = runner.executeAllDetailed(
                "# @assert status == 201\nGET http://127.0.0.1:${server.address.port}/",
                null,
                null,
                null
            ) {}

            assertTrue(successful.successful)
            assertContains(successful.output, "PASS status == 200")
            assertFalse(failed.successful)
            assertContains(failed.output, "FAIL status == 201")
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun executesResponseHandlersBeforeNextRequestAndReportsLogsAndTests() {
        val receivedPaths = Collections.synchronizedList(mutableListOf<String>())
        val receivedRequestBody = AtomicReference("")
        val progressOutput = AtomicReference("")
        val outputAtSecondRequest = AtomicReference("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/first") { exchange ->
            receivedPaths += exchange.requestURI.path
            receivedRequestBody.set(exchange.requestBody.bufferedReader().use { it.readText() })
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.responseHeaders.add("X-Result", "created")
            exchange.responseHeaders.add("X-Tag", "one")
            exchange.responseHeaders.add("X-Tag", "two")
            val body = """{"id":7}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/second") { exchange ->
            receivedPaths += exchange.requestURI.path
            outputAtSecondRequest.set(progressOutput.get())
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
        val history = mutableListOf<HttpHistoryRecord>()
        val runner = HttpRequestRunner(historyRecorder = history::add)
        try {
            val source = """### first
POST http://127.0.0.1:${server.address.port}/first
Accept: application/json
Content-Type: application/json

{"payload":"only"}

> {%
client.log("status", response.status);
client.test("response body id", () => client.assert(response.body.id === 7));
client.test("response facade and request context", () => {
  client.assert(response.headers.valueOf("x-result") === "created");
  client.assert(response.headers.valuesOf("X-Tag").length === 2);
  client.assert(response.contentType.mimeType === "application/json");
  client.assert(response.contentType.charset === "UTF-8");
  client.assert(request.method === "POST");
  client.assert(request.url.endsWith("/first"));
  client.assert(request.headers.valueOf("content-type") === "application/json");
  client.assert(request.body.trim() === "{\"payload\":\"only\"}");
});
client.test("named failing test", () => client.assert(false, "sample failure"));
%}
### second
GET http://127.0.0.1:${server.address.port}/second
"""

            val result = runner.executeAll(source) { progressOutput.set(it) }

            assertEquals(listOf("/first", "/second"), receivedPaths)
            assertEquals("{\"payload\":\"only\"}\n", receivedRequestBody.get())
            assertContains(result, "LOG: status 200")
            assertContains(result, "TESTS: 2 passed, 1 failed")
            assertContains(result, "PASS: response body id")
            assertContains(result, "PASS: response facade and request context")
            assertContains(result, "FAIL: named failing test — sample failure")
            assertContains(outputAtSecondRequest.get(), "PASS: response body id")
            assertFalse(outputAtSecondRequest.get().contains("Request 2/2"))
            assertEquals(2, history.size)
            assertEquals("{\"payload\":\"only\"}\n", history.first().request.bodyPreview)
            assertTrue(history.all { it.error == null })
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun appliesGlobalVariablesAndHeadersToLaterRequestsInTheRunOnly() {
        val receivedPaths = Collections.synchronizedList(mutableListOf<String>())
        val sessionHeaders = Collections.synchronizedList(mutableListOf<String?>())
        val choiceHeaders = Collections.synchronizedList(mutableListOf<String?>())
        val fileHeaders = Collections.synchronizedList(mutableListOf<String?>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/login") { exchange ->
            receivedPaths += exchange.requestURI.toString()
            sessionHeaders += exchange.requestHeaders.getFirst("X-Session")
            val body = """{"token":"secret-token"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/resource") { exchange ->
            receivedPaths += exchange.requestURI.toString()
            sessionHeaders += exchange.requestHeaders.getFirst("X-Session")
            choiceHeaders += exchange.requestHeaders.getFirst("X-Choice")
            fileHeaders += exchange.requestHeaders.getFirst("X-File")
            val body = """{"ok":true}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/after-clear") { exchange ->
            receivedPaths += exchange.requestURI.toString()
            sessionHeaders += exchange.requestHeaders.getFirst("X-Session")
            choiceHeaders += exchange.requestHeaders.getFirst("X-Choice")
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
        val history = mutableListOf<HttpHistoryRecord>()
        val runner = HttpRequestRunner(historyRecorder = history::add)
        try {
            val source = """@shared = file-value
### login
POST http://127.0.0.1:${server.address.port}/login

> {%
client.global.set("token", response.body.token);
client.global.set("shared", "global-value");
client.global.headers.set("X-Session", response.body.token);
client.global.headers.set("X-Choice", "global-choice");
%}
### resource
GET http://127.0.0.1:${server.address.port}/resource/{{token}}?shared={{shared}}
X-Choice: request-choice
X-File: {{shared}}

> {%
client.test("global token is available", () => client.assert(client.global.get("token") === "secret-token", "token was not stored"));
client.test("global value is available", () => client.assert(client.global.get("shared") === "global-value", "global value was not stored"));
client.test("global token is not empty", () => client.assert(!client.global.isEmpty("token"), "token was empty"));
client.test("clear global state", () => {
  client.global.clear("token");
  client.global.headers.clear("x-session");
  client.global.headers.clear("X-Choice");
});
%}
### afterClear
GET http://127.0.0.1:${server.address.port}/after-clear
"""

            val result = runner.executeAll(source) {}
            val isolated = runner.executeAll("GET http://127.0.0.1:${server.address.port}/isolation/{{token}}", {})

            assertEquals(
                listOf("/login", "/resource/secret-token?shared=file-value", "/after-clear"),
                receivedPaths
            )
            assertEquals(listOf(null, "secret-token", null), sessionHeaders)
            assertEquals(listOf("request-choice", null), choiceHeaders)
            assertEquals(listOf("file-value"), fileHeaders)
            assertContains(result, "PASS: global token is available")
            assertContains(result, "PASS: global value is available")
            assertContains(result, "PASS: global token is not empty")
            assertContains(isolated, "Unresolved variable: token")
            assertEquals(3, history.size)
            assertEquals(
                "http://127.0.0.1:${server.address.port}/resource/{{token}}?shared={{shared}}",
                history[1].request.url
            )
            assertFalse(history[1].request.headers.any { it.name == "X-Session" })
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun sharesGlobalVariablesAcrossIndependentRequestsButRunAllStartsClear() {
        val receivedPaths = Collections.synchronizedList(mutableListOf<String>())
        val receivedHeaders = Collections.synchronizedList(mutableListOf<String?>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedPaths += exchange.requestURI.path
            receivedHeaders += exchange.requestHeaders.getFirst("X-Session")
            val body = """{"token":"saved-token"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """GET http://127.0.0.1:${server.address.port}/save

> {%
client.global.set("token", response.body.token);
client.global.headers.set("X-Session", response.body.token);
%}
### independent
GET http://127.0.0.1:${server.address.port}/use/{{token}}
"""
            val saveOutput = runner.executeAt(source, 0) {}
            val independentOffset = source.indexOf("GET http://", source.indexOf("### independent"))
            val useOutput = runner.executeAt(source, independentOffset) {}
            val runAllOutput = runner.executeAll("GET http://127.0.0.1:${server.address.port}/all/{{token}}") {}

            assertContains(saveOutput, "RESPONSE HANDLER")
            assertContains(useOutput, "GET http://127.0.0.1:${server.address.port}/use/{{token}}")
            assertContains(runAllOutput, "Unresolved variable: token")
            assertEquals(listOf("/save", "/use/saved-token"), receivedPaths)
            assertEquals(listOf(null, "saved-token"), receivedHeaders)
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun doesNotSendRequestWhenEarlierHandlerDidNotSetItsGlobalVariable() {
        val receivedPaths = Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedPaths += exchange.requestURI.path
            val body = "{}".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """GET http://127.0.0.1:${server.address.port}/first

> {% client.log("first response completed"); %}
### missingGlobal
GET http://127.0.0.1:${server.address.port}/second/{{missing}}
"""

            val result = runner.executeAll(source) {}

            assertEquals(listOf("/first"), receivedPaths)
            assertContains(result, "Unresolved variable: missing")
            assertContains(result, "The dependent request was not sent.")
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun reportsScriptErrorsWithoutStoppingLaterRequestsOrSavingThemToHistory() {
        val receivedPaths = Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedPaths += exchange.requestURI.path
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val history = mutableListOf<HttpHistoryRecord>()
        val runner = HttpRequestRunner(historyRecorder = history::add)
        try {
            val source = """### failing
GET http://127.0.0.1:${server.address.port}/first

> {% throw new Error("handler failed"); %}
### next
GET http://127.0.0.1:${server.address.port}/second
"""

            val result = runner.executeAll(source) {}

            assertEquals(listOf("/first", "/second"), receivedPaths)
            assertContains(result, "SCRIPT ERROR:")
            assertContains(result, "handler failed")
            assertEquals(2, history.size)
            assertTrue(history.all { it.error == null })
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun skipsResponseHandlerWhenResponseBodyExceedsCaptureLimit() {
        val receivedPaths = Collections.synchronizedList(mutableListOf<String>())
        val largeBody = ByteArray(1_048_577) { 'x'.code.toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/large") { exchange ->
            receivedPaths += exchange.requestURI.path
            exchange.sendResponseHeaders(200, largeBody.size.toLong())
            exchange.responseBody.use { it.write(largeBody) }
        }
        server.createContext("/next") { exchange ->
            receivedPaths += exchange.requestURI.path
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """### large
GET http://127.0.0.1:${server.address.port}/large

> {% client.log("must not run"); %}
### next
GET http://127.0.0.1:${server.address.port}/next
"""

            val result = runner.executeAll(source) {}

            assertEquals(listOf("/large", "/next"), receivedPaths)
            assertContains(result, "Response body exceeds the 1 MiB handler limit")
            assertFalse(result.contains("must not run"))
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun executesGraphQlQueryAsPostWithResolvedVariablesAndOperationName() {
        val receivedMethod = AtomicReference<String>()
        val receivedHeaders = AtomicReference<Map<String, String>>()
        val receivedBody = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/graphql") { exchange ->
            receivedMethod.set(exchange.requestMethod)
            receivedHeaders.set(mapOf(
                "content-type" to exchange.requestHeaders.getFirst("Content-Type").orEmpty(),
                "accept" to exchange.requestHeaders.getFirst("Accept").orEmpty(),
                "variables" to exchange.requestHeaders.getFirst(HttpGraphQlRequestAdapter.VARIABLES_HEADER).orEmpty()
            ))
            receivedBody.set(exchange.requestBody.use { it.readBytes().toString(Charsets.UTF_8) })
            val response = """{"data":{"country":{"name":"United States"}}}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        val history = mutableListOf<HttpHistoryRecord>()
        val runner = HttpRequestRunner(historyRecorder = history::add)
        try {
            val source = """@countryCode = US
GRAPHQL http://127.0.0.1:${server.address.port}/graphql
X-GraphQL-Variables: {"code":"{{countryCode}}"}
X-GraphQL-Operation-Name: CountryByCode

query CountryByCode(${'$'}code: ID!) {
  country(code: ${'$'}code) { name }
}
"""

            val result = runner.executeAll(source) {}
            val body = JsonParser.parseString(receivedBody.get()).asJsonObject

            assertEquals("POST", receivedMethod.get())
            assertTrue(receivedHeaders.get().getValue("content-type").startsWith("application/json"))
            assertEquals("application/graphql-response+json, application/json", receivedHeaders.get().getValue("accept"))
            assertEquals("", receivedHeaders.get().getValue("variables"))
            assertEquals("CountryByCode", body.get("operationName").asString)
            assertEquals("US", body.getAsJsonObject("variables").get("code").asString)
            assertContains(body.get("query").asString, "query CountryByCode")
            assertContains(result, "POST http://127.0.0.1:${server.address.port}/graphql")
            assertContains(result, "United States")
            assertEquals("POST", history.single().request.method)
            assertContains(history.single().request.bodyPreview.orEmpty(), "operationName")
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun invalidGraphQlMetadataPreventsRunAllFromSendingAnyRequests() {
        val receivedRequestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedRequestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """GET http://127.0.0.1:${server.address.port}/first
### invalid GraphQL
GRAPHQL http://127.0.0.1:${server.address.port}/graphql
X-GraphQL-Variables: [1, 2]

query { viewer { id } }
"""

            val result = runner.executeAll(source) {}

            assertEquals(0, receivedRequestCount.get())
            assertContains(result, "Cannot run file; no requests were sent.")
            assertContains(result, "X-GraphQL-Variables must contain a valid JSON object.")
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun responseCookiesCanBeStoredAndUsedByLaterRequests() {
        val receivedCookie = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/login") { exchange ->
            exchange.responseHeaders.add("Set-Cookie", "session=server-cookie; Path=/; HttpOnly")
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.createContext("/profile") { exchange ->
            receivedCookie.set(exchange.requestHeaders.getFirst("Cookie"))
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val history = mutableListOf<HttpHistoryRecord>()
        val runner = HttpRequestRunner(historyRecorder = history::add)
        try {
            val source = """### login
GET http://127.0.0.1:${server.address.port}/login

> {%
const session = response.cookiesByName("session")[0];
client.assert(session.value === "server-cookie");
client.global.set("sessionCookie", session.value);
%}

### profile
GET http://127.0.0.1:${server.address.port}/profile
Cookie: session={{sessionCookie}}

> {%
client.test("cookie was sent", () => client.assert(request.headers.valueOf("Cookie") === "session=server-cookie"));
%}
"""

            val result = runner.executeAll(source) {}

            assertEquals("session=server-cookie", receivedCookie.get())
            assertContains(result, "PASS: cookie was sent")
            assertFalse(result.contains("SCRIPT ERROR"))
            assertFalse(result.contains("server-cookie"))
            assertFalse(history.toString().contains("server-cookie"))
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun reportsAssertionResultsAndContinuesRunAllAfterFailures() {
        val receivedPaths = Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/first") { exchange ->
            receivedPaths += exchange.requestURI.path
            exchange.responseHeaders.add("Content-Type", "application/json")
            val body = """{"id":1}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/second") { exchange ->
            receivedPaths += exchange.requestURI.path
            exchange.responseHeaders.add("Content-Type", "application/json")
            val body = """{"ok":true}""".toByteArray()
            exchange.sendResponseHeaders(202, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val history = mutableListOf<HttpHistoryRecord>()
        val runner = HttpRequestRunner(historyRecorder = history::add)
        try {
            val source = """### first
# @assert status == 200
# @assert header Content-Type contains application/json
# @assert json $.id == 2
GET http://127.0.0.1:${server.address.port}/first
### second
# @assert status >= 202
# @assert json $.ok == true
GET http://127.0.0.1:${server.address.port}/second
"""

            val result = runner.executeAll(source) {}

            assertEquals(listOf("/first", "/second"), receivedPaths)
            assertContains(result, "FAIL json $.id == 2")
            assertContains(result, "PASS json $.ok == true")
            assertContains(result, "ASSERTION SUMMARY\n-----------------\n4 passed, 1 failed")
            assertContains(result, "Request 1 — first — json $.id == 2")
            assertEquals(listOf(true, true, false), history[0].assertions.map { it.passed })
            assertEquals(listOf(true, true), history[1].assertions.map { it.passed })
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun resolvesDynamicVariablesOncePerRequestAndRefreshesThemForLaterRequests() {
        val receivedValues = Collections.synchronizedList(mutableListOf<Triple<String, String, String>>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val urlValue = exchange.requestURI.rawQuery.substringAfter("id=")
            val headerValue = exchange.requestHeaders.getFirst("X-Request-Id")
            val repeatedValue = exchange.requestHeaders.getFirst("X-Request-Id-Again")
            receivedValues += Triple(urlValue, headerValue, repeatedValue)
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """### first
GET http://127.0.0.1:${server.address.port}/?id={{${'$'}uuid}}
X-Request-Id: {{${'$'}uuid}}
X-Request-Id-Again: {{${'$'}uuid}}
### second
GET http://127.0.0.1:${server.address.port}/?id={{${'$'}uuid}}
X-Request-Id: {{${'$'}uuid}}
X-Request-Id-Again: {{${'$'}uuid}}
"""

            runner.executeAll(source) {}

            assertEquals(2, receivedValues.size)
            receivedValues.forEach { (urlValue, headerValue, repeatedValue) ->
                assertEquals(urlValue, headerValue)
                assertEquals(urlValue, repeatedValue)
            }
            assertTrue(receivedValues[0].first != receivedValues[1].first)
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun invalidDynamicVariablesPreventRunAllFromSendingRequests() {
        val receivedRequestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedRequestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """### first
GET http://127.0.0.1:${server.address.port}/first
### invalid
GET http://127.0.0.1:${server.address.port}/second?id={{${'$'}random.integer(5, 5)}}
"""

            val result = runner.executeAll(source) {}

            assertEquals(0, receivedRequestCount.get())
            assertContains(result, "Cannot run file; no requests were sent.")
            assertContains(result, "Dynamic integer lower bound must be less than its upper bound.")
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun malformedAssertionsPreventRunAllFromSendingRequests() {
        val receivedRequestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedRequestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """### first
# @assert status == 200
GET http://127.0.0.1:${server.address.port}/first
### invalid
# @assert status =
GET http://127.0.0.1:${server.address.port}/second
"""

            val result = runner.executeAll(source) {}

            assertEquals(0, receivedRequestCount.get())
            assertContains(result, "Cannot run file; no requests were sent.")
            assertContains(result, "Expected status assertion")
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun chainsEarlierResponseBodyAndHeaderValuesIntoLaterRequests() {
        val receivedAuthorization = AtomicReference<String?>()
        val receivedSession = AtomicReference<String?>()
        val receivedResourceId = AtomicReference<String?>()
        val receivedBody = AtomicReference<String?>()
        val receivedQuery = AtomicReference<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/login") { exchange ->
            exchange.responseHeaders.add("X-Api-Token", "header-secret")
            val body = """{"data":{"token":"body-secret","items":[{"id":42}]}}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/resource") { exchange ->
            receivedAuthorization.set(exchange.requestHeaders.getFirst("Authorization"))
            receivedSession.set(exchange.requestHeaders.getFirst("X-Session"))
            receivedResourceId.set(exchange.requestHeaders.getFirst("X-Resource-Id"))
            receivedBody.set(exchange.requestBody.bufferedReader().use { it.readText() })
            receivedQuery.set(exchange.requestURI.rawQuery)
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val history = mutableListOf<HttpHistoryRecord>()
        val runner = HttpRequestRunner(historyRecorder = history::add)
        try {
            val source = """### login
GET http://127.0.0.1:${server.address.port}/login
### resource
POST http://127.0.0.1:${server.address.port}/resource?token={{ login.response.body.$.data.token }}
Authorization: Bearer {{login.response.body.$.data.token}}
X-Session: {{login.response.headers.X-Api-Token }}
X-Resource-Id: {{ login.response.body.$.data.items[0].id}}
Content-Type: application/json

{"accessToken":"{{ login.response.body.$.data.token }}"}
"""

            val result = runner.executeAll(source) {}

            assertEquals("Bearer body-secret", receivedAuthorization.get())
            assertEquals("header-secret", receivedSession.get())
            assertEquals("42", receivedResourceId.get())
            assertEquals("token=body-secret", receivedQuery.get())
            assertEquals("""{"accessToken":"body-secret"}""" + "\n", receivedBody.get())
            assertContains(result, "HTTP 200")
            assertContains(result, "Authorization: [REDACTED]")
            assertFalse(result.contains("Authorization: Bearer body-secret"))
            assertEquals(2, history.size)
            assertEquals(
                """{"accessToken":"{{ login.response.body.$.data.token }}"}""" + "\n",
                history[1].request.bodyPreview
            )
            assertFalse(history[1].request.bodyPreview.orEmpty().contains("body-secret"))
            assertFalse(history[1].request.headers.any { it.value.contains("header-secret") })
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun rejectsUnknownResponseReferencesBeforeSendingAnyRequest() {
        val receivedRequestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedRequestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """GET http://127.0.0.1:${server.address.port}/first
### dependent
GET http://127.0.0.1:${server.address.port}/second?id={{missing.response.body.$.id}}
"""

            val result = runner.executeAll(source) {}

            assertContains(result, "no requests were sent")
            assertContains(result, "Unknown named request 'missing'")
            assertEquals(0, receivedRequestCount.get())
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun rejectsForwardResponseReferencesBeforeSendingAnyRequest() {
        val receivedRequestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedRequestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """### dependent
GET http://127.0.0.1:${server.address.port}/dependent?id={{later.response.body.$.id}}
### later
GET http://127.0.0.1:${server.address.port}/later
"""

            val result = runner.executeAll(source) {}

            assertContains(result, "no requests were sent")
            assertContains(result, "must refer to an earlier request")
            assertEquals(0, receivedRequestCount.get())
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun unresolvedResponseSelectorPreventsDependentRequestFromBeingSent() {
        val receivedPaths = Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedPaths += exchange.requestURI.path
            val body = if (exchange.requestURI.path == "/first") "{\"user\":{}}".toByteArray() else ByteArray(0)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = """### first
GET http://127.0.0.1:${server.address.port}/first
### dependent
GET http://127.0.0.1:${server.address.port}/second?id={{first.response.body.$.user.id}}
"""

            val result = runner.executeAll(source) {}

            assertEquals(listOf("/first"), receivedPaths)
            assertContains(result, "Response selector '$.user.id' was not found")
            assertContains(result, "dependent request was not sent")
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun rejectsResponseReferencesWhenRunningOnlyOneRequest() {
        val source = """### dependent
GET http://example.test/?id={{first.response.body.$.id}}
"""
        val runner = HttpRequestRunner()
        try {
            val result = runner.executeAt(source, source.indexOf("GET")) {}

            assertContains(result, "only available when running the whole file")
        } finally {
            runner.dispose()
        }
    }

    @Test
    fun recordsStructuredRequestAndResponseHistory() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Set-Cookie", "session=private-cookie")
            val body = "saved".toByteArray()
            exchange.sendResponseHeaders(201, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val history = mutableListOf<HttpHistoryRecord>()
        val runner = HttpRequestRunner(historyRecorder = { history.add(it) })
        try {
            val source = "POST http://127.0.0.1:${server.address.port}/history\nAuthorization: Bearer private-token\nContent-Type: text/plain\n\nrequest body"
            val result = runner.executeAt(source, 0) {}

            assertContains(result, "RESPONSE\n------\nHTTP 201")
            val record = history.single()
            assertEquals("POST", record.request.method)
            assertEquals("request body", record.request.bodyPreview)
            assertEquals("[REDACTED]", record.request.headers.first { it.name == "Authorization" }.value)
            assertEquals(201, record.response?.statusCode)
            assertEquals("saved", record.response?.bodyPreview)
            assertEquals("[REDACTED]", record.response?.headers?.first { it.name.equals("Set-Cookie", true) }?.value)
            assertFalse(result.contains("private-token"))
            assertFalse(result.contains("private-cookie"))
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun loadsSelectedEnvironmentBeforeSendingRequest() {
        var receivedPath = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedPath = exchange.requestURI.path
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val serviceDirectory = Files.createDirectories(tempDirectory.resolve("service"))
        val requestFile = Files.createFile(serviceDirectory.resolve("requests.http"))
        Files.writeString(
            tempDirectory.resolve("http-client.env.json"),
            """{"dev":{"host":"invalid.example.test"}}"""
        )
        Files.writeString(
            serviceDirectory.resolve("http-client.private.env.json"),
            """{"dev":{"host":"127.0.0.1:${server.address.port}"}}"""
        )
        val runner = HttpRequestRunner()
        try {
            val result = runner.executeAll(
                "GET http://{{host}}/env\n",
                requestFile.toString(),
                tempDirectory.toString(),
                "dev"
            ) {}

            assertEquals("/env", receivedPath)
            assertContains(result, "HTTP 200")
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun invalidLaterRequestPreventsEarlierRequestsFromBeingSent() {
        val receivedRequestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            receivedRequestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        try {
            val source = "GET http://127.0.0.1:${server.address.port}/first\n### second\nGET http://example.test/{{unsupported}}\n"
            val result = runner.executeAll(source) {}

            assertContains(result, "no requests were sent")
            assertEquals(0, receivedRequestCount.get())
        } finally {
            runner.dispose()
            server.stop(0)
        }
    }

    @Test
    fun cancellationPreventsRemainingRequestsFromStarting() {
        val enteredSlowRequest = CountDownLatch(1)
        val releaseSlowRequest = CountDownLatch(1)
        val nextRequestCount = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/slow") { exchange ->
            enteredSlowRequest.countDown()
            releaseSlowRequest.await(5, TimeUnit.SECONDS)
            try {
                val body = "done".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            } catch (_: IOException) {
                exchange.close()
            }
        }
        server.createContext("/next") { exchange ->
            nextRequestCount.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val runner = HttpRequestRunner()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val source = "GET http://127.0.0.1:${server.address.port}/slow\n### second\nGET http://127.0.0.1:${server.address.port}/next\n"
            val requests = HttpRequestParser.parseAll(source).map { assertIs<RequestParseResult.Success>(it).request }
            val future = executor.submit<String> { runner.execute(requests) {} }

            assertTrue(enteredSlowRequest.await(3, TimeUnit.SECONDS))
            runner.cancel()
            releaseSlowRequest.countDown()
            val result = future.get(3, TimeUnit.SECONDS)

            assertContains(result, "Request cancelled")
            assertContains(result, "Remaining requests were not run")
            assertEquals(0, nextRequestCount.get())
        } finally {
            releaseSlowRequest.countDown()
            runner.dispose()
            executor.shutdownNow()
            server.stop(0)
        }
    }
}
