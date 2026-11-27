package dev.httpclientij.engine

import com.sun.net.httpserver.HttpServer
import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.RequestParseResult
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertIs

class HttpTransportTest {
    @Test
    fun routesRequestsThroughSelectedProxy() {
        val serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        val requestLine = executor.submit<String> {
            serverSocket.accept().use { socket ->
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                val line = reader.readLine()
                while (reader.readLine()?.isNotEmpty() == true) Unit
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray())
                line
            }
        }
        val selector = FixedProxySelector(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", serverSocket.localPort)))
        val transport = HttpTransport(ideProxySelector = selector)
        try {
            val request = parseRequest("GET http://example.invalid/proxy-check\n")
            val result = transport.newCall(request).execute().use { transport.formatResponse(it, 1) }

            assertContains(requestLine.get(3, TimeUnit.SECONDS), "GET http://example.invalid/proxy-check")
            assertContains(result, "HTTP 200")
            assertTrue(selector.selectionCount > 0)
        } finally {
            transport.dispose()
            serverSocket.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun authenticatesToHttpProxyAfterChallenge() {
        val serverSocket = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        val proxyAuthorizations = executor.submit<List<String?>> {
            List(2) { index ->
                serverSocket.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    reader.readLine()
                    var authorization: String? = null
                    while (true) {
                        val line = reader.readLine()
                        if (line.isEmpty()) break
                        if (line.startsWith("Proxy-Authorization:", true)) {
                            authorization = line.substringAfter(':').trim()
                        }
                    }
                    val response = if (index == 0) {
                        "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"test\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    } else {
                        "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                    }
                    socket.getOutputStream().write(response.toByteArray())
                    authorization
                }
            }
        }
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", serverSocket.localPort))
        val authenticator = proxyAuthenticator { _, _, _ ->
            PasswordAuthentication("user", "pass".toCharArray())
        }
        val transport = HttpTransport(
            ideProxySelector = FixedProxySelector(proxy),
            ideProxyAuthenticator = authenticator
        )
        try {
            val request = parseRequest("GET http://example.invalid/auth-check\n")
            val result = transport.newCall(request).execute().use { transport.formatResponse(it, 1) }

            assertEquals(listOf(null, "Basic dXNlcjpwYXNz"), proxyAuthorizations.get(3, TimeUnit.SECONDS))
            assertContains(result, "HTTP 200")
        } finally {
            transport.dispose()
            serverSocket.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun formatsRequestDetailsAndRedactsCredentialHeaders() {
        val transport = HttpTransport()
        try {
            val request = parseRequest(
                "POST http://example.invalid/detail-check\nAuthorization: Bearer private-token\nX-Trace: visible\n\nrequest body"
            )
            val result = transport.formatRequest(request)

            assertContains(result, "REQUEST\n------\nPOST http://example.invalid/detail-check")
            assertContains(result, "Authorization: [REDACTED]")
            assertContains(result, "X-Trace: visible")
            assertContains(result, "request body")
            assertFalse(result.contains("private-token"))
        } finally {
            transport.dispose()
        }
    }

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
            assertContains(result, "RESPONSE\n------\nHTTP 201")
            assertContains(result, "echo:hello\n")
        } finally {
            transport.dispose()
            server.stop(0)
        }
    }

    private fun parseRequest(source: String) =
        assertIs<RequestParseResult.Success>(HttpRequestParser.parseAt(source, 0)).request

    private class FixedProxySelector(private val proxy: Proxy) : ProxySelector() {
        var selectionCount = 0
            private set

        override fun select(uri: URI): List<Proxy> {
            selectionCount++
            return listOf(proxy)
        }

        override fun connectFailed(uri: URI, socketAddress: SocketAddress, exception: IOException) = Unit
    }
}
