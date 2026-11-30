package dev.httpclientij.language

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpResponseHandlerEditorSupportTest {
    @Test
    fun findsMultilineInlineAndIncompleteHandlerRegions() {
        val multiline = "GET https://example.test\n\n> {%\nconst id = 1;\n%}\n"
        val multilineRegion = HttpResponseHandlerRegionDetector.findAll(multiline).single()
        assertEquals(multiline.indexOf("> {%"), multilineRegion.openingStart)
        assertEquals(multiline.indexOf("> {%") + 4, multilineRegion.codeStart)
        assertEquals(multiline.indexOf("%}", multiline.indexOf("const")), multilineRegion.closingStart)

        val inline = "GET https://example.test\n\n> {% client.log(1); %}\n"
        assertEquals(1, HttpResponseHandlerRegionDetector.findAll(inline).size)
        assertNull(HttpResponseHandlerRegionDetector.findContaining(inline, inline.indexOf("%}")))

        val incomplete = "GET https://example.test\n\n> {%\nclient.global."
        val incompleteRegion = HttpResponseHandlerRegionDetector.findAll(incomplete).single()
        assertNull(incompleteRegion.closingStart)
        assertTrue(incompleteRegion.containsCode(incomplete.length))
    }

    @Test
    fun detectsCompletionContextsForSupportedApiChains() {
        val source = "GET https://example.test\n\n> {%\nclient.glo"
        val context = assertNotNull(HttpResponseHandlerCompletionContextDetector.detect(source, source.length))
        assertEquals("client", context.memberPath)
        assertEquals("glo", context.prefix)
        assertEquals(source.length - 3, context.replacementStart)

        val headerSource = "GET https://example.test\n\n> {%\nresponse.headers.val"
        val headerContext = assertNotNull(
            HttpResponseHandlerCompletionContextDetector.detect(headerSource, headerSource.length)
        )
        assertEquals("response.headers", headerContext.memberPath)
        assertEquals("val", headerContext.prefix)
    }

    @Test
    fun doesNotSuggestApiCompletionsInsideStringsCommentsOrOutsideHandlers() {
        val string = "GET https://example.test\n\n> {%\nconst value = \"client.glo"
        val comment = "GET https://example.test\n\n> {%\n// client.glo"
        val blockComment = "GET https://example.test\n\n> {%\n/* client.glo"
        val requestBody = "POST https://example.test\n\nclient.glo"

        assertNull(HttpResponseHandlerCompletionContextDetector.detect(string, string.length))
        assertNull(HttpResponseHandlerCompletionContextDetector.detect(comment, comment.length))
        assertNull(HttpResponseHandlerCompletionContextDetector.detect(blockComment, blockComment.length))
        assertNull(HttpResponseHandlerCompletionContextDetector.detect(requestBody, requestBody.length))
        val variableInHandler = "GET https://example.test\n\n> {%\n{{"
        assertFalse(HttpVariableAutoPopupTrigger.shouldSchedule(variableInHandler, variableInHandler.length, '{'))
    }

    @Test
    fun highlightsJavaScriptTokensAndHandlerDelimitersSeparately() {
        val source = "GET https://example.test\n\n> {% const id = 12; client.log(\"ok\"); // done %}\n"
        val region = HttpResponseHandlerRegionDetector.findAll(source).single()
        val highlights = HttpResponseHandlerSyntaxHighlighter.highlights(
            source,
            region.codeStart,
            region.closingStart!!
        )

        assertTrue(highlights.any { source.substring(it.start, it.end) == "const" && it.attributes == HttpSyntaxAttributes.RESPONSE_HANDLER_KEYWORD })
        assertTrue(highlights.any { source.substring(it.start, it.end) == "12" && it.attributes == HttpSyntaxAttributes.RESPONSE_HANDLER_NUMBER })
        assertTrue(highlights.any { source.substring(it.start, it.end) == "\"ok\"" && it.attributes == HttpSyntaxAttributes.RESPONSE_HANDLER_STRING })
        assertTrue(highlights.any { source.substring(it.start, it.end) == "// done " && it.attributes == HttpSyntaxAttributes.RESPONSE_HANDLER_COMMENT })
        assertEquals("> {%", source.substring(region.openingStart, region.openingEnd))
        assertEquals("%}", source.substring(region.closingStart, region.closingEnd))
    }
}
