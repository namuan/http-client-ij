package dev.httpclientij.language

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.codeStyle.CodeStyleSettingsManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class HttpReformatCodeIntegrationTest : BasePlatformTestCase() {
    fun testReformatCodeFormatsSupportedBodiesAndPreservesOtherRequestText() {
        val source = """POST https://example.test/one
Content-Type: application/json

{"one":1}
### invalid
POST https://example.test/invalid
Content-Type: application/json

{invalid}
### plain
POST https://example.test/plain
Content-Type: text/plain

plain body
### vendor
POST https://example.test/vendor
Content-Type: application/problem+json; charset=utf-8

{"nested":{"ok":true}}"""
        val expected = """POST https://example.test/one
Content-Type: application/json

{
    "one": 1
}
### invalid
POST https://example.test/invalid
Content-Type: application/json

{invalid}
### plain
POST https://example.test/plain
Content-Type: text/plain

plain body
### vendor
POST https://example.test/vendor
Content-Type: application/problem+json; charset=utf-8

{
    "nested": {
        "ok": true
    }
}"""
        val file = myFixture.configureByText("requests.http", source)
        val indentOptions = CodeStyleSettingsManager.getInstance(project).currentSettings.getIndentOptions(file.fileType)
        val originalIndentSize = indentOptions.INDENT_SIZE
        indentOptions.INDENT_SIZE = 4

        try {
            WriteCommandAction.runWriteCommandAction(project) {
                CodeStyleManager.getInstance(project).reformatText(file, 0, file.textLength)
            }
        } finally {
            indentOptions.INDENT_SIZE = originalIndentSize
        }

        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertEquals(expected, file.text)
    }

    fun testReformatCodeFormatsXmlAndLeavesMalformedOrUnsupportedBodiesAlone() {
        val source = """POST https://example.test/xml
Content-Type: application/xml; charset=utf-8

<root xmlns="urn:test"><item>value</item><p>Hello <b>world</b>!</p></root>
### vendor
POST https://example.test/vendor
Content-Type: application/problem+xml; profile=problem

<problem><title>Failure</title></problem>
### malformed
POST https://example.test/malformed
Content-Type: text/xml

<broken>
### plain
POST https://example.test/plain
Content-Type: text/plain

<plain><child/></plain>"""
        val expected = """POST https://example.test/xml
Content-Type: application/xml; charset=utf-8

<root xmlns="urn:test">
    <item>value</item>
    <p>Hello <b>world</b>!</p>
</root>
### vendor
POST https://example.test/vendor
Content-Type: application/problem+xml; profile=problem

<problem>
    <title>Failure</title>
</problem>
### malformed
POST https://example.test/malformed
Content-Type: text/xml

<broken>
### plain
POST https://example.test/plain
Content-Type: text/plain

<plain><child/></plain>"""
        val file = myFixture.configureByText("xml.http", source)
        val indentOptions = CodeStyleSettingsManager.getInstance(project).currentSettings.getIndentOptions(file.fileType)
        val originalIndentSize = indentOptions.INDENT_SIZE
        indentOptions.INDENT_SIZE = 4

        try {
            WriteCommandAction.runWriteCommandAction(project) {
                CodeStyleManager.getInstance(project).reformatText(file, 0, file.textLength)
            }
        } finally {
            indentOptions.INDENT_SIZE = originalIndentSize
        }

        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertEquals(expected, file.text)
    }

    fun testReformatCodeLimitsFormattingToTheRequestedRange() {
        val source = """POST https://example.test/one
Content-Type: application/json

{"one":1}
### second
POST https://example.test/two
Content-Type: application/json

{"two":2}"""
        val file = myFixture.configureByText("range.http", source)
        val secondRequestStart = source.indexOf("### second")
        val indentOptions = CodeStyleSettingsManager.getInstance(project).currentSettings.getIndentOptions(file.fileType)
        val originalIndentSize = indentOptions.INDENT_SIZE
        indentOptions.INDENT_SIZE = 2

        try {
            WriteCommandAction.runWriteCommandAction(project) {
                CodeStyleManager.getInstance(project).reformatText(file, 0, secondRequestStart)
            }
        } finally {
            indentOptions.INDENT_SIZE = originalIndentSize
        }

        val expected = """POST https://example.test/one
Content-Type: application/json

{
  "one": 1
}
### second
POST https://example.test/two
Content-Type: application/json

{"two":2}"""
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertEquals(expected, file.text)
    }
}
