package dev.httpclientij.language

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpResponseHandlerCompletionIntegrationTest : BasePlatformTestCase() {
    fun testCompletesClientGlobalResponseAndRequestMembers() {
        myFixture.configureByText(
            "global.http",
            "GET https://example.test\n\n> {%\nclient.glo<caret>\n%}"
        )
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("global"))

        myFixture.configureByText(
            "headers.http",
            "GET https://example.test\n\n> {%\nresponse.headers.val<caret>\n%}"
        )
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().containsAll(listOf("valueOf", "valuesOf")))

        myFixture.configureByText(
            "global-headers.http",
            "GET https://example.test\n\n> {%\nclient.global.headers.s<caret>\n%}"
        )
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("set"))

        myFixture.configureByText(
            "cookies.http",
            "GET https://example.test\n\n> {%\nresponse.cookiesByN<caret>\n%}"
        )
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("cookiesByName"))

        myFixture.configureByText(
            "request.http",
            "GET https://example.test\n\n> {%\nrequest.<caret>\n%}"
        )
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().containsAll(listOf("method", "url", "headers", "body")))
    }

    fun testDoesNotOfferHandlerApiInStringsOrOutsideHandlersAndKeepsVariableCompletion() {
        myFixture.configureByText(
            "string.http",
            "GET https://example.test\n\n> {%\nconst text = \"client.glo<caret>\";\n%}"
        )
        myFixture.completeBasic()
        assertFalse(myFixture.lookupElementStrings.orEmpty().contains("global"))

        myFixture.configureByText("outside.http", "GET https://example.test client.glo<caret>")
        myFixture.completeBasic()
        assertFalse(myFixture.lookupElementStrings.orEmpty().contains("global"))

        myFixture.configureByText(
            "variables.http",
            "@host = example.test\nGET https://{{ho<caret>}}"
        )
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("host"))
    }
}
