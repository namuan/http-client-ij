package dev.httpclientij.engine

import com.sun.net.httpserver.HttpServer
import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.RequestParseResult
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs

class HttpTransportTest {
    @Test
    fun sendsParsedMethodHeadersAndBodyToLocalServer() {
        var receivedMethod = ""
        var receivedHeader = ""
        var receivedBody = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/echo") { exchange ->
            receivedMethod = exchange.requestMethod
            receivedHeader = exchange.requestHeaders.getFirst("X-Trace")
            receivedBody = exchange.requestBody.bufferedReader().use { it.readText() }
            val response = "echo:$receivedBody".toByteArray()
            exchange.sendResponseHeaders(201, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        val transport = HttpTransport()
        try {
            val source = "POST http://127.0.0.1:${server.address.port}/echo\nX-Trace: spike\nContent-Type: text/plain\n\nhello\n"
            val request = assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, 0)).request
            val result = transport.newCall(request).execute().use { transport.formatResponse(it, 1) }

            assertEquals("POST", receivedMethod)
            assertEquals("spike", receivedHeader)
            assertEquals("hello\n", receivedBody)
            assertContains(result, "HTTP 201")
            assertContains(result, "echo:hello\n")
        } finally {
            transport.dispose()
            server.stop(0)
        }
    }
}
