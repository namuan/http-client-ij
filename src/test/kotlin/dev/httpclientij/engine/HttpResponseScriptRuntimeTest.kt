package dev.httpclientij.engine

import dev.httpclientij.core.HttpHeader
import dev.httpclientij.core.HttpRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpResponseScriptRuntimeTest {
    private val runtime = HttpResponseScriptRuntime()

    @Test
    fun evaluatesEs6ResponseAssertionsAndQueuedTests() {
        val result = runtime.execute(
            """
                const expectedStatus = 200;
                let handlerFinished = false;
                client.test("status and body", () => {
                    client.assert(response.status === expectedStatus, `Expected status ${'$'}{expectedStatus}`);
                    client.assert(response.body.user.id === 7, "Unexpected user id");
                    client.assert(handlerFinished, "Test ran before the handler finished");
                });
                client.log("response status", response.status);
                handlerFinished = true;
            """.trimIndent(),
            200,
            mapOf("user" to mapOf("id" to 7))
        )

        assertNull(result.error)
        assertEquals(listOf("response status 200"), result.logs)
        assertEquals(1, result.tests.size)
        assertEquals("status and body", result.tests.single().name)
        assertTrue(result.tests.single().passed)
    }

    @Test
    fun exposesHeadersContentTypeAndReadOnlyRequestContext() {
        val request = HttpRequest(
            name = null,
            method = "POST",
            url = "https://example.test/items",
            httpVersion = null,
            headers = listOf(HttpHeader("X-Request", "request-header")),
            body = "request body",
            bodyStartOffset = null,
            sourceStart = 0,
            sourceEnd = 0
        )
        val exchange = HttpResponseScriptExchange(
            responseStatus = 201,
            responseBody = mapOf("id" to 7),
            responseHeaders = listOf(
                HttpHeader("X-Result", "created"),
                HttpHeader("X-Tag", "one"),
                HttpHeader("X-Tag", "two")
            ),
            contentType = HttpResponseScriptContentType("application/json", "UTF-8"),
            request = request
        )

        val result = runtime.execute(
            """
                client.test("response and request facade", () => {
                    client.assert(response.headers.valueOf("x-result") === "created");
                    client.assert(response.headers.valuesOf("X-Tag").length === 2);
                    client.assert(response.contentType.mimeType === "application/json");
                    client.assert(response.contentType.charset === "UTF-8");
                    client.assert(request.method === "POST");
                    client.assert(request.url === "https://example.test/items");
                    client.assert(request.headers.valueOf("x-request") === "request-header");
                    client.assert(request.body === "request body");
                });
            """.trimIndent(),
            exchange
        )

        assertNull(result.error)
        assertTrue(result.tests.single().passed)
    }

    @Test
    fun exposesResponseCookiesAndFiltersThemByName() {
        val request = HttpRequest(
            name = null,
            method = "GET",
            url = "https://example.test/login",
            httpVersion = null,
            headers = emptyList(),
            body = null,
            bodyStartOffset = null,
            sourceStart = 0,
            sourceEnd = 0
        )
        val exchange = HttpResponseScriptExchange(
            responseStatus = 200,
            responseBody = emptyMap<String, Any>(),
            responseHeaders = listOf(
                HttpHeader("Set-Cookie", "session=first; Path=/; HttpOnly; Secure; SameSite=Lax"),
                HttpHeader("Set-Cookie", "session=second; Path=/; Max-Age=3600"),
                HttpHeader("Set-Cookie", "theme=light; Domain=example.test; Expires=Wed, 21 Oct 2030 07:28:00 GMT")
            ),
            request = request
        )

        val result = runtime.execute(
            """
                const cookies = response.cookies();
                const sessions = response.cookiesByName("session");
                client.test("all cookies are exposed", () => client.assert(cookies.length === 3));
                client.test("name filtering preserves duplicates", () => {
                    client.assert(sessions.length === 2);
                    client.assert(sessions[0].name === "session");
                    client.assert(sessions[0].value === "first");
                    client.assert(sessions[0].path === "/");
                    client.assert(sessions[0].httpOnly === true);
                    client.assert(sessions[0].secure === true);
                    client.assert(sessions[1].value === "second");
                });
                client.test("cookie attributes and missing names", () => {
                    client.assert(cookies[2].domain === "example.test");
                    client.assert(cookies[2].value === "light");
                    client.assert(response.cookiesByName("missing").length === 0);
                });
            """.trimIndent(),
            exchange
        )

        assertNull(result.error)
        assertTrue(result.tests.all { it.passed }, result.tests.toString())
    }

    @Test
    fun clientExitStopsTheHandlerAndStillRunsTestsRegisteredBeforeExit() {
        val result = runtime.execute(
            """
                client.test("registered test", () => client.assert(true));
                client.log("before exit");
                client.exit();
                client.log("after exit");
                client.test("unreachable test", () => client.assert(false));
            """.trimIndent(),
            200,
            emptyMap<String, Any>()
        )

        assertNull(result.error)
        assertEquals(listOf("before exit"), result.logs)
        assertEquals(listOf("registered test"), result.tests.map { it.name })
        assertTrue(result.tests.single().passed)
    }

    @Test
    fun sharesGlobalVariablesAndHeadersAcrossHandlerExecutions() {
        val state = HttpResponseScriptGlobalState()
        val exchange = HttpResponseScriptExchange(200, emptyMap<String, Any>())

        val setResult = runtime.execute(
            """
                client.global.set("id", 7);
                client.global.set("blank", "");
                client.global.headers.set("X-Session", "secret");
                client.global.headers.set("x-session", "updated");
            """.trimIndent(),
            exchange,
            state
        )
        val readAndClearResult = runtime.execute(
            """
                client.test("stored number", () => client.assert(client.global.get("id") === "7", "number was not stored as text"));
                client.test("missing value", () => client.assert(client.global.get("missing") === null, "missing value was not null"));
                client.test("empty value", () => client.assert(client.global.isEmpty("blank"), "empty value was not empty"));
                client.test("missing key", () => client.assert(client.global.isEmpty("missing"), "missing value was not empty"));
                client.test("stored value", () => client.assert(!client.global.isEmpty("id"), "stored value was empty"));
                client.test("clear state", () => {
                    client.global.clear("id");
                    client.global.headers.clear("X-SESSION");
                    client.global.clearAll();
                });
            """.trimIndent(),
            exchange,
            state
        )

        assertNull(setResult.error)
        assertNull(readAndClearResult.error)
        assertTrue(readAndClearResult.tests.all { it.passed }, readAndClearResult.tests.toString())
        assertTrue(state.variables.isEmpty())
        assertTrue(state.headers.isEmpty())
    }

    @Test
    fun preventsGuestJavaHostAccess() {
        val result = runtime.execute(
            """
                client.test("host access is unavailable", () => {
                    let blocked = false;
                    try {
                        Java.type("java.lang.System");
                    } catch (error) {
                        blocked = true;
                    }
                    client.assert(blocked, "Java host access was available");
                });
            """.trimIndent(),
            200,
            emptyMap<String, Any>()
        )

        assertNull(result.error)
        assertTrue(result.tests.single().passed)
    }

    @Test
    fun reportsTopLevelScriptErrors() {
        val result = runtime.execute("client.assert(false, 'expected failure')", 200, emptyMap<String, Any>())

        assertNotNull(result.error)
        assertFalse(result.error.isBlank())
        assertTrue(result.tests.isEmpty())
    }

    @Test
    fun stopsScriptsThatExceedTheStatementLimit() {
        val result = runtime.execute("while (true) {}", 200, emptyMap<String, Any>())

        assertNotNull(result.error)
        assertFalse(result.error.isBlank())
    }
}
