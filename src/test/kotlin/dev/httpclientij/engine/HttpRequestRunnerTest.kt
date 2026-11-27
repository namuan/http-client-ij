package dev.httpclientij.engine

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
