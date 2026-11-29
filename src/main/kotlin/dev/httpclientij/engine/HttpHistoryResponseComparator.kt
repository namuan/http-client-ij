package dev.httpclientij.engine

import java.util.Locale

object HttpHistoryResponseComparator {
    fun compare(first: HttpHistoryRecord, second: HttpHistoryRecord): String {
        val firstResponse = first.response ?: return "The first history record has no response to compare."
        val secondResponse = second.response ?: return "The second history record has no response to compare."
        return buildString {
            append("RESPONSE COMPARISON\n===================\n")
            append("FIRST · ").append(first.recordedAt).append('\n')
            append(first.request.method).append(' ').append(first.request.url).append('\n')
            append("SECOND · ").append(second.recordedAt).append('\n')
            append(second.request.method).append(' ').append(second.request.url).append("\n\n")
            append("STATUS\n------\n")
            if (firstResponse.statusCode == secondResponse.statusCode &&
                firstResponse.statusMessage == secondResponse.statusMessage
            ) {
                append("Unchanged: HTTP ").append(firstResponse.statusCode).append(' ')
                    .append(firstResponse.statusMessage).append('\n')
            } else {
                append("FIRST: HTTP ").append(firstResponse.statusCode).append(' ')
                    .append(firstResponse.statusMessage).append('\n')
                append("SECOND: HTTP ").append(secondResponse.statusCode).append(' ')
                    .append(secondResponse.statusMessage).append('\n')
            }
            append("\nHEADERS\n-------\n")
            append(compareHeaders(firstResponse, secondResponse))
            append("\nBODY\n----\n")
            append(compareBodies(firstResponse, secondResponse))
        }
    }

    private fun compareHeaders(first: HttpHistoryResponse, second: HttpHistoryResponse): String {
        val firstHeaders = groupedHeaders(first)
        val secondHeaders = groupedHeaders(second)
        val names = (firstHeaders.keys + secondHeaders.keys).toSortedSet()
        val differences = names.mapNotNull { name ->
            val left = firstHeaders[name]
            val right = secondHeaders[name]
            when {
                left == null -> "+ ${right!!.name}: ${right.values.joinToString(", ")}"
                right == null -> "- ${left.name}: ${left.values.joinToString(", ")}"
                left.values == right.values -> null
                else -> buildString {
                    append("~ ").append(left.name).append('\n')
                    append("  FIRST: ").append(left.values.joinToString(", ")).append('\n')
                    append("  SECOND: ").append(right.values.joinToString(", "))
                }
            }
        }
        return differences.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: "No header differences.\n"
    }

    private fun groupedHeaders(response: HttpHistoryResponse): Map<String, HeaderGroup> = response.headers
        .groupBy { it.name.lowercase(Locale.ROOT) }
        .mapValues { (_, headers) -> HeaderGroup(headers.first().name, headers.map { it.value }) }

    private fun compareBodies(first: HttpHistoryResponse, second: HttpHistoryResponse): String {
        val firstLines = first.bodyPreview.split('\n')
        val secondLines = second.bodyPreview.split('\n')
        if (first.bodyPreview == second.bodyPreview) {
            val truncation = first.bodyTruncated != second.bodyTruncated
            return if (truncation) {
                "Body preview text matches, but truncation status differs.\nFIRST truncated: ${first.bodyTruncated}\nSECOND truncated: ${second.bodyTruncated}\n"
            } else {
                "No body differences.\n"
            }
        }
        val cellCount = (firstLines.size + 1L) * (secondLines.size + 1L)
        if (cellCount > MAX_DIFF_CELLS) return sideBySideBodies(first, second)
        val width = secondLines.size + 1
        val directions = ByteArray(cellCount.toInt())
        var previous = IntArray(width)
        for (row in 1..firstLines.size) {
            val current = IntArray(width)
            for (column in 1..secondLines.size) {
                val index = row * width + column
                when {
                    firstLines[row - 1] == secondLines[column - 1] -> {
                        current[column] = previous[column - 1] + 1
                        directions[index] = DIAGONAL
                    }
                    previous[column] >= current[column - 1] -> {
                        current[column] = previous[column]
                        directions[index] = UP
                    }
                    else -> {
                        current[column] = current[column - 1]
                        directions[index] = LEFT
                    }
                }
            }
            previous = current
        }
        val diff = mutableListOf<String>()
        var row = firstLines.size
        var column = secondLines.size
        while (row > 0 || column > 0) {
            when {
                row == 0 -> diff += "+ ${secondLines[--column]}"
                column == 0 -> diff += "- ${firstLines[--row]}"
                directions[row * width + column] == DIAGONAL -> diff += "  ${firstLines[--row].also { column-- }}"
                directions[row * width + column] == UP -> diff += "- ${firstLines[--row]}"
                else -> diff += "+ ${secondLines[--column]}"
            }
        }
        val truncationNote = if (first.bodyTruncated || second.bodyTruncated) {
            "\nPreview truncated · first=${first.bodyTruncated}, second=${second.bodyTruncated}"
        } else {
            ""
        }
        return diff.asReversed().joinToString("\n") + truncationNote + "\n"
    }

    private fun sideBySideBodies(first: HttpHistoryResponse, second: HttpHistoryResponse): String = buildString {
        append("Body previews differ; inline diff omitted for these large line counts.\n")
        append("FIRST BODY\n----------\n").append(first.bodyPreview)
        append("\n\nSECOND BODY\n-----------\n").append(second.bodyPreview)
        append("\nPreview truncated · first=").append(first.bodyTruncated)
            .append(", second=").append(second.bodyTruncated).append('\n')
    }

    private data class HeaderGroup(val name: String, val values: List<String>)

    private const val DIAGONAL: Byte = 1
    private const val UP: Byte = 2
    private const val LEFT: Byte = 3
    private const val MAX_DIFF_CELLS = 4_000_000L
}
