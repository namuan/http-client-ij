package dev.httpclientij.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HttpRequestBodyFormatterTest {
    @Test
    fun formatsOnlyTheJsonBodyAndPreservesDuplicateKeys() {
        val source = "POST https://example.test/items\ncontent-type: Application/JSON; charset=utf-8\n\n{\"a\":1,\"a\":null,\"nested\":[true,{\"x\":\"y\"}]}"

        val result = assertIs<HttpBodyFormatResult.Formatted>(
            HttpRequestBodyFormatter.formatAt(source, source.indexOf("nested"))
        )

        assertEquals(source.indexOf('{'), result.startOffset)
        assertEquals(source.length, result.endOffset)
        assertEquals(
            """{
  "a": 1,
  "a": null,
  "nested": [
    true,
    {
      "x": "y"
    }
  ]
}""",
            result.body
        )
    }

    @Test
    fun supportsVendorJsonTypesAndPreservesCrLfAndFinalNewline() {
        val source = "POST https://example.test/\r\nContent-Type: application/problem+json\r\n\r\n{\"ok\":true}\r\n"

        val result = assertIs<HttpBodyFormatResult.Formatted>(
            HttpRequestBodyFormatter.formatAt(source, source.indexOf("true"))
        )

        assertEquals("{\r\n  \"ok\": true\r\n}\r\n", result.body)
    }

    @Test
    fun preservesQuotedVariableReferencesWithoutResolvingThem() {
        val source = "POST https://example.test/\nContent-Type: application/json\n\n{\"id\":\"{{itemId}}\"}"

        val result = assertIs<HttpBodyFormatResult.Formatted>(
            HttpRequestBodyFormatter.formatAt(source, source.indexOf("itemId"))
        )

        assertTrue(result.body.contains("\"{{itemId}}\""))
    }

    @Test
    fun leavesInvalidJsonAndUnsupportedContentTypesUnchanged() {
        val invalidJson = "POST https://example.test/\nContent-Type: application/json\n\n{bad}"
        val plainText = "POST https://example.test/\nContent-Type: text/plain\n\nhello"

        val invalidResult = assertIs<HttpBodyFormatResult.Failure>(
            HttpRequestBodyFormatter.formatAt(invalidJson, invalidJson.indexOf("bad"))
        )
        val unsupportedResult = assertIs<HttpBodyFormatResult.Failure>(
            HttpRequestBodyFormatter.formatAt(plainText, plainText.indexOf("hello"))
        )

        assertTrue(invalidResult.message.contains("valid JSON"))
        assertTrue(unsupportedResult.message.contains("Content-Type"))
    }

    @Test
    fun formatsEverySupportedBodyInRangeAndSkipsUnsupportedBodies() {
        val source = """POST https://example.test/one
Content-Type: application/json

{"one":1}
### second
POST https://example.test/two
Content-Type: text/plain

plain text
### third
POST https://example.test/three
Content-Type: application/problem+json

{"three":3}"""

        val replacements = HttpRequestBodyFormatter.formatAll(source)

        assertEquals(2, replacements.size)
        val formatted = replacements.asReversed().fold(source) { text, replacement ->
            text.replaceRange(replacement.startOffset, replacement.endOffset, replacement.body)
        }
        assertTrue(formatted.contains("""{
  "one": 1
}"""))
        assertTrue(formatted.contains("Content-Type: text/plain\n\nplain text"))
        assertTrue(formatted.contains("""{
  "three": 3
}"""))
    }

    @Test
    fun doesNotFormatWhenCaretIsOutsideTheBody() {
        val source = "POST https://example.test/\nContent-Type: application/json\n\n{\"ok\":true}"

        val result = HttpRequestBodyFormatter.formatAt(source, source.indexOf("POST"))

        assertIs<HttpBodyFormatResult.Failure>(result)
    }
}
