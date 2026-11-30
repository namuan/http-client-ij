package dev.httpclientij.engine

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
