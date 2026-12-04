package dev.httpclientij.engine

import dev.httpclientij.core.HttpRequestBodyFormatter
import okhttp3.MediaType
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

internal class HttpLiveBodies(private val saveFiles: Boolean) : AutoCloseable {
    private var inlineRemaining = 1_048_576
    private var fileBytesRemaining = 64L * 1024 * 1024
    private var directory: Path? = null
    private var closed = false

    @Volatile
    var savedDirectory: Path? = null
        private set

    val inlineLimit: Int get() = minOf(inlineRemaining, 256 * 1024)

    fun inline(text: String, mediaType: MediaType?): String? {
        if (text.length > inlineLimit) return null
        val isJson = mediaType?.subtype?.let { it == "json" || it.endsWith("+json") } == true
        val display = if (isJson) {
            runCatching { HttpRequestBodyFormatter.prettyPrintJson(text, "  ", inlineLimit) }.getOrDefault(text)
        } else {
            text
        }
        inlineRemaining -= display.length
        return display
    }

    @Synchronized
    fun file(label: String, extension: String, length: Long, open: () -> InputStream): String {
        if (!saveFiles || closed) return "[$label body is too large or binary; not displayed]"
        if (length > fileBytesRemaining || fileBytesRemaining == 0L) return limitMessage(label)
        var file: Path? = null
        return try {
            val folder = directory ?: Files.createTempDirectory("http-client-bodies-").also { directory = it }
            val target = Files.createTempFile(folder, label.lowercase(Locale.ROOT) + "-", extension)
            file = target
            var copied = 0L
            var exceeded = false
            open().use { input ->
                Files.newOutputStream(target).use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), fileBytesRemaining - copied + 1).toInt())
                        if (count == -1) break
                        if (count > fileBytesRemaining - copied) {
                            exceeded = true
                            break
                        }
                        output.write(buffer, 0, count)
                        copied += count
                    }
                }
            }
            if (exceeded) {
                Files.deleteIfExists(target)
                limitMessage(label)
            } else {
                fileBytesRemaining -= copied
                savedDirectory = folder
                "[$label body saved to: $target]"
            }
        } catch (_: IOException) {
            file?.let { runCatching { Files.deleteIfExists(it) } }
            "[$label body could not be saved]"
        } catch (_: SecurityException) {
            file?.let { runCatching { Files.deleteIfExists(it) } }
            "[$label body could not be saved]"
        }
    }

    private fun limitMessage(label: String) = "[$label body exceeds the remaining 64 MiB per-run file budget; not saved]"

    @Synchronized
    override fun close() {
        closed = true
        savedDirectory = null
        directory?.let { folder ->
            runCatching {
                Files.newDirectoryStream(folder).use { entries -> entries.forEach { Files.deleteIfExists(it) } }
                Files.deleteIfExists(folder)
            }
        }
        directory = null
    }
}
