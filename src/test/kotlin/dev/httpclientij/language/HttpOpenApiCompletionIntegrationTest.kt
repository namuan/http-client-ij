package dev.httpclientij.language

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpOpenApiCompletionIntegrationTest : BasePlatformTestCase() {
    fun testCompletesOpenApiMethodsAndConfiguredEndpointUrls() {
        val projectRoot = Paths.get(project.basePath!!)
        Files.writeString(
            projectRoot.resolve(OpenApiSpecLoader.CONFIG_FILE_NAME),
            """{"specs":["api.json"]}"""
        )
        Files.writeString(
            projectRoot.resolve("api.json"),
            """{"openapi":"3.0.3","servers":[{"url":"https://api.example.test/v1"}],"paths":{"/users":{"get":{"parameters":[{"name":"search","in":"query","schema":{"type":"string"}}]},"post":{"requestBody":{"content":{"application/vnd.user+json":{"schema":{"type":"object","properties":{"name":{"type":"string"}}}}}}}},"/users/{userId}":{"get":{"parameters":[{"name":"X-Tenant","in":"header","required":true,"schema":{"type":"string","enum":["internal","external"]}}]}}}}"""
        )
        assertEquals(3, OpenApiSpecLoader.load(projectRoot).size)
        assertEquals(3, project.getService(OpenApiSpecService::class.java).operations().size)
        myFixture.configureByText("methods.http", "GE<caret>\n")
        assertEquals("GE\n", myFixture.file.text)
        assertEquals("GE", HttpRequestLineCompletionContextDetector.detect(myFixture.file.text, 2)?.prefix)

        myFixture.completeBasic()

        assertTrue(
            myFixture.lookupElementStrings.orEmpty().contains("GET"),
            "Completion items: ${myFixture.lookupElementStrings?.toList()}"
        )
        myFixture.configureByText("graphql-method.http", "GRA<caret>\n")
        myFixture.completeBasic()

        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("GRAPHQL"))

        myFixture.configureByText("paths.http", "GET https://api.example.test/v1/us<caret>")
        myFixture.completeBasic()

        val endpointCompletions = myFixture.lookupElementStrings.orEmpty()
        assertTrue(endpointCompletions.contains("https://api.example.test/v1/users"))
        assertTrue(endpointCompletions.contains("https://api.example.test/v1/users/{userId}"))

        myFixture.configureByText("query-parameters.http", "GET https://api.example.test/v1/users?<caret>")
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("search="))

        myFixture.configureByText(
            "operation-header.http",
            "GET https://api.example.test/v1/users/123\nX-T<caret>"
        )
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("X-Tenant: "))

        myFixture.configureByText(
            "operation-header-value.http",
            "GET https://api.example.test/v1/users/123\nX-Tenant: int<caret>"
        )
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("internal"))

        myFixture.configureByText(
            "request-body-example.http",
            "POST https://api.example.test/v1/users\nContent-Type: application/vnd.user+json\n\n<caret>"
        )
        myFixture.completeBasic()
        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("{\"name\":\"string\"}"))

        myFixture.configureByText("dynamic.http", "GET https://example.test/{{\$<caret>}}\n")
        myFixture.completeBasic()

        val dynamicVariables = myFixture.lookupElementStrings.orEmpty()
        assertTrue(dynamicVariables.contains("\$uuid"))
        assertTrue(dynamicVariables.contains("\$random.integer(0, 1000)"))
        assertTrue(dynamicVariables.contains("\$random.alphanumeric(10)"))

        myFixture.configureByText("dynamic-functions.http", "GET https://example.test/{{\$random.i<caret>\n")
        myFixture.completeBasic()

        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("\$random.integer(0, 1000)}}"))

        myFixture.configureByText("mixed-variables.http", "@host = api.example.test\nGET https://example.test/{{<caret>}}\n")
        myFixture.completeBasic()

        val mixedVariables = myFixture.lookupElementStrings.orEmpty()
        assertTrue(mixedVariables.contains("host"))
        assertTrue(mixedVariables.contains("\$uuid"))

        myFixture.configureByText("graphql-query.http", "GRAPHQL https://example.test/graphql\n\nmu<caret>\n")
        myFixture.completeBasic()

        assertTrue(myFixture.lookupElementStrings.orEmpty().contains("mutation"))
        assertFalse(myFixture.lookupElementStrings.orEmpty().contains("subscription"))
    }
}
