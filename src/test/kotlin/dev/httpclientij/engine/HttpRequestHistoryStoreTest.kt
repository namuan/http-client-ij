package dev.httpclientij.engine

import com.google.gson.JsonParser
import dev.httpclientij.core.HttpResponseAssertionResult
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HttpRequestHistoryStoreTest {
    @TempDir
    lateinit var tempDirectory: Path

    @Test
    fun writesSelfContainedStructuredJson() {
        val store = HttpRequestHistoryStore(tempDirectory)
        val record = sampleRecord("2026-01-02T03:04:05Z")

        val file = store.save(record)
        val json = JsonParser.parseString(Files.readString(file)).asJsonObject

        assertTrue(file.startsWith(tempDirectory.resolve(".idea/http-client-ij/history")))
        assertEquals(2, json.get("schemaVersion").asInt)
        assertEquals(record.recordedAt, json.get("recordedAt").asString)
        assertEquals("POST", json.getAsJsonObject("request").get("method").asString)
        assertEquals("https://example.test/items", json.getAsJsonObject("request").get("url").asString)
        assertEquals(201, json.getAsJsonObject("response").get("statusCode").asInt)
        assertEquals("created", json.getAsJsonObject("response").get("bodyPreview").asString)
        assertTrue(json.get("error").isJsonNull)
        assertTrue(json.getAsJsonArray("assertions")[0].asJsonObject.get("passed").asBoolean)
    }

    @Test
    fun loadsNewestRecordsAndSkipsMalformedFiles() {
        val store = HttpRequestHistoryStore(tempDirectory)
        store.save(sampleRecord("2026-01-02T03:04:05Z"))
        store.save(sampleRecord("2026-01-02T03:04:06Z"))
        Files.writeString(store.directory().resolve("broken.json"), "{")

        val entries = store.load()

        assertEquals(2, entries.size)
        assertEquals("2026-01-02T03:04:06Z", entries.first().record.recordedAt)
        assertEquals("POST", entries.first().record.request.method)
        assertEquals(201, entries.first().record.response?.statusCode)
    }

    @Test
    fun keepsOnlyConfiguredNumberOfHistoryFiles() {
        val store = HttpRequestHistoryStore(tempDirectory, maxFiles = 2)

        val first = store.save(sampleRecord("2026-01-02T03:04:05Z"))
        store.save(sampleRecord("2026-01-02T03:04:06Z"))
        store.save(sampleRecord("2026-01-02T03:04:07Z"))

        val files = Files.list(store.directory()).use { paths ->
            paths.filter { it.fileName.toString().endsWith(".json") }.toList()
        }
        assertEquals(2, files.size)
        assertTrue(Files.notExists(first))
    }

    private fun sampleRecord(recordedAt: String) = HttpHistoryRecord(
        recordedAt = recordedAt,
        request = HttpHistoryRequest(
            name = "create item",
            method = "POST",
            url = "https://example.test/items",
            httpVersion = null,
            headers = listOf(HttpHistoryHeader("Authorization", "[REDACTED]")),
            bodyPreview = "{\"name\":\"demo\"}",
            bodyTruncated = false
        ),
        response = HttpHistoryResponse(
            statusCode = 201,
            statusMessage = "Created",
            elapsedMillis = 42,
            headers = listOf(HttpHistoryHeader("Content-Type", "application/json")),
            bodyPreview = "created",
            bodyTruncated = false
        ),
        error = null,
        assertions = listOf(HttpResponseAssertionResult("status == 201", true, null))
    )
}
