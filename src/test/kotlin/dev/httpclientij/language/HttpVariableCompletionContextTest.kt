package dev.httpclientij.language

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class HttpVariableCompletionContextTest {
    @Test
    fun detectsIncompleteVariableInRequestLine() {
        val source = "GET https://{{ser"

        val context = assertIs<HttpVariableCompletionContext>(
            HttpVariableCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("ser", context.prefix)
        assertEquals(source.indexOf("{{") + 2, context.replacementStart)
        assertEquals(true, context.appendClosingDelimiter)
    }

    @Test
    fun detectsPaddedVariableNamesWithoutAllowingSpacesInsideNames() {
        val source = "GET https://example.test/{{ foo"
        val context = assertIs<HttpVariableCompletionContext>(
            HttpVariableCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("foo", context.prefix)
        assertEquals(source.indexOf("foo"), context.replacementStart)

        val invalid = "GET https://example.test/{{foo bar"
        assertNull(HttpVariableCompletionContextDetector.detect(invalid, invalid.length))
    }

    @Test
    fun schedulesAutoPopupWhenAnOpeningVariableDelimiterIsCompleted() {
        val source = "GET https://example.test/{{"

        assertEquals(true, HttpVariableAutoPopupTrigger.shouldSchedule(source, source.length, '{'))
        assertEquals(false, HttpVariableAutoPopupTrigger.shouldSchedule(source.dropLast(1), source.length - 1, '{'))
        assertEquals(false, HttpVariableAutoPopupTrigger.shouldSchedule("# {{", 4, '{'))
        assertEquals(false, HttpVariableAutoPopupTrigger.shouldSchedule(source, source.length, 'x'))
    }

    @Test
    fun detectsDynamicVariablePrefixesAndFunctionArguments() {
        val source = "GET https://example.test/{{\$random.integer(100, "

        val context = assertIs<HttpVariableCompletionContext>(
            HttpVariableCompletionContextDetector.detect(source, source.length)
        )

        assertEquals("\$random.integer(100, ", context.prefix)
        assertEquals(true, context.isDynamic)
        assertEquals(true, context.appendClosingDelimiter)
    }

    @Test
    fun detectsIncompleteVariableInHeadersAndBodies() {
        val header = "GET https://example.test/\nAuthorization: Bearer {{tok"
        val body = "POST https://example.test/\n\n{\"token\": \"{{tok"
        val bodyComment = "POST https://example.test/\n\n# {{tok"

        assertEquals(
            "tok",
            assertIs<HttpVariableCompletionContext>(
                HttpVariableCompletionContextDetector.detect(header, header.length)
            ).prefix
        )
        assertEquals(
            "tok",
            assertIs<HttpVariableCompletionContext>(
                HttpVariableCompletionContextDetector.detect(body, body.length)
            ).prefix
        )
        assertEquals(
            "tok",
            assertIs<HttpVariableCompletionContext>(
                HttpVariableCompletionContextDetector.detect(bodyComment, bodyComment.length)
            ).prefix
        )
    }

    @Test
    fun preservesAnExistingClosingDelimiter() {
        val source = "GET https://{{serv}}"
        val context = assertIs<HttpVariableCompletionContext>(
            HttpVariableCompletionContextDetector.detect(source, source.indexOf("}}"))
        )

        assertEquals("serv", context.prefix)
        assertEquals(false, context.appendClosingDelimiter)
    }

    @Test
    fun ignoresCommentsClosedPlaceholdersAndInvalidNames() {
        val comment = "GET https://example.test/\n# {{secret"
        val closed = "GET https://{{server}}"
        val invalid = "GET https://{{server name"

        assertNull(HttpVariableCompletionContextDetector.detect(comment, comment.length))
        assertNull(HttpVariableCompletionContextDetector.detect(closed, closed.length))
        assertNull(HttpVariableCompletionContextDetector.detect(invalid, invalid.length))
    }
}
