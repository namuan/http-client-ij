package dev.httpclientij.engine

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

class HttpRequestHistoryStore(
    private val projectDirectory: Path,
    private val maxFiles: Int = MAX_FILES
) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().serializeNulls().create()
    private val historyDirectory = projectDirectory.resolve(".idea/http-client-ij/history")

    init {
        require(maxFiles > 0)
    }

    fun save(record: HttpHistoryRecord): Path {
        Files.createDirectories(historyDirectory)
        val timestamp = Instant.parse(record.recordedAt)
        val fileName = "${FILE_TIMESTAMP.format(timestamp)}-${UUID.randomUUID()}.json"
        val target = historyDirectory.resolve(fileName)
        val temporary = Files.createTempFile(historyDirectory, ".history-", ".tmp")
        try {
            Files.writeString(temporary, gson.toJson(record), StandardOpenOption.TRUNCATE_EXISTING)
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
        pruneHistory()
        return target
    }

    fun directory(): Path = historyDirectory

    private fun pruneHistory() {
        val files = Files.list(historyDirectory).use { paths ->
            paths.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                .toList()
        }
        files.sortedByDescending { it.fileName.toString() }
            .drop(maxFiles)
            .forEach { Files.deleteIfExists(it) }
    }

    private companion object {
        const val MAX_FILES = 100
        val FILE_TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
            .withZone(ZoneOffset.UTC)
    }
}
