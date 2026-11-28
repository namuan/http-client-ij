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
    fun formatsXmlWithoutChangingMixedContentNamespacesOrCdata() {
        val source = "POST https://example.test/\nContent-Type: application/xml; charset=utf-8\n\n<x:root xmlns:x=\"urn:test\"><x:item x:id=\"a\">value</x:item><p>Hello <b>world</b>!</p><raw><![CDATA[<tag>&raw]]></raw></x:root>"

        val result = assertIs<HttpBodyFormatResult.Formatted>(
            HttpRequestBodyFormatter.formatAt(source, source.indexOf("<x:root"))
        )

        assertTrue(result.body.contains("xmlns:x=\"urn:test\""))
        assertTrue(result.body.contains("\n  <x:item"))
        assertTrue(result.body.contains("Hello <b>world</b>!"), result.body)
        assertTrue(result.body.contains("<![CDATA[<tag>&raw]]>"))
    }

    @Test
    fun formatsXmlMediaTypesAndSkipsMalformedOrUnsupportedBodies() {
        val source = """POST https://example.test/one
Content-Type: text/xml; charset=utf-8

<one><child>value</child></one>
### vendor
POST https://example.test/two
Content-Type: application/problem+xml; version=1

<problem><title>Failure</title></problem>
### malformed
POST https://example.test/three
Content-Type: application/xml

<broken>
### plain
POST https://example.test/four
Content-Type: text/plain

<plain><child/></plain>"""

        val replacements = HttpRequestBodyFormatter.formatAll(source)
        val formatted = replacements.asReversed().fold(source) { text, replacement ->
            text.replaceRange(replacement.startOffset, replacement.endOffset, replacement.body)
        }

        assertEquals(2, replacements.size)
        assertTrue(formatted.contains("Content-Type: text/xml; charset=utf-8\n\n<one>\n  <child>value</child>\n</one>"))
        assertTrue(formatted.contains("Content-Type: application/problem+xml; version=1\n\n<problem>"))
        assertTrue(formatted.contains("Content-Type: application/xml\n\n<broken>"))
        assertTrue(formatted.contains("Content-Type: text/plain\n\n<plain><child/></plain>"))
    }

    @Test
    fun preservesXmlDeclarationSpaceRulesAndCharacterReferences() {
        val source = """POST https://example.test/
Content-Type: application/xml

<?xml version="1.0" encoding="UTF-8"?><root xml:space="preserve"><child>before&#13;after</child><child>two</child></root>"""

        val result = assertIs<HttpBodyFormatResult.Formatted>(
            HttpRequestBodyFormatter.formatAt(source, source.indexOf("<root"))
        )

        assertTrue(result.body.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"))
        assertTrue(result.body.contains("<root xml:space=\"preserve\"><child>before&#13;after</child><child>two</child></root>"))
    }

    @Test
    fun formatsXmlWithTabIndentation() {
        val source = "POST https://example.test/\nContent-Type: application/xml\n\n<root><child><leaf/></child></root>"

        val result = HttpRequestBodyFormatter.formatAll(source, indentUnit = "\t").single()

        assertTrue(result.body.contains("\n\t<child>"))
        assertTrue(result.body.contains("\n\t\t<leaf/>"))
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
