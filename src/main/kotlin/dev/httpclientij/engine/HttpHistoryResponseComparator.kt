package dev.httpclientij.engine

import java.util.Locale

data class HttpHistoryResponseDifference(
    val requestChanged: Boolean,
    val statusChanged: Boolean,
    val changedHeaderNames: Set<String>,
    val firstChangedBodyLines: Set<Int>,
    val secondChangedBodyLines: Set<Int>,
    val bodyTruncationChanged: Boolean
) {
    val hasDifferences: Boolean
        get() = requestChanged || statusChanged || changedHeaderNames.isNotEmpty() ||
            firstChangedBodyLines.isNotEmpty() || secondChangedBodyLines.isNotEmpty() || bodyTruncationChanged
}

object HttpHistoryResponseComparator {
    fun compare(first: HttpHistoryRecord, second: HttpHistoryRecord): HttpHistoryResponseDifference {
        val firstResponse = requireNotNull(first.response)
        val secondResponse = requireNotNull(second.response)
        val firstHeaders = groupedHeaders(firstResponse)
        val secondHeaders = groupedHeaders(secondResponse)
        val changedHeaders = (firstHeaders.keys + secondHeaders.keys).filterTo(mutableSetOf()) { name ->
            firstHeaders[name] != secondHeaders[name]
        }
        val bodyDiff = compareBodyLines(firstResponse.bodyPreview, secondResponse.bodyPreview)
        return HttpHistoryResponseDifference(
            requestChanged = first.request.method != second.request.method || first.request.url != second.request.url,
            statusChanged = firstResponse.statusCode != secondResponse.statusCode ||
                firstResponse.statusMessage != secondResponse.statusMessage,
            changedHeaderNames = changedHeaders,
            firstChangedBodyLines = bodyDiff.first,
            secondChangedBodyLines = bodyDiff.second,
            bodyTruncationChanged = firstResponse.bodyTruncated != secondResponse.bodyTruncated
        )
    }

    private fun groupedHeaders(response: HttpHistoryResponse): Map<String, List<String>> = response.headers
        .groupBy { it.name.lowercase(Locale.ROOT) }
        .mapValues { (_, headers) -> headers.map { it.value } }

    private fun compareBodyLines(firstBody: String, secondBody: String): Pair<Set<Int>, Set<Int>> {
        if (firstBody == secondBody) return emptySet<Int>() to emptySet()
        val firstLines = firstBody.split('\n')
        val secondLines = secondBody.split('\n')
        val cellCount = (firstLines.size + 1L) * (secondLines.size + 1L)
        if (cellCount > MAX_DIFF_CELLS) return broadBodyDifferences(firstLines, secondLines)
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
        val firstChanged = mutableSetOf<Int>()
        val secondChanged = mutableSetOf<Int>()
        var row = firstLines.size
        var column = secondLines.size
        while (row > 0 || column > 0) {
            when {
                row == 0 -> secondChanged += --column
                column == 0 -> firstChanged += --row
                directions[row * width + column] == DIAGONAL -> {
                    row--
                    column--
                }
                directions[row * width + column] == UP -> firstChanged += --row
                else -> secondChanged += --column
            }
        }
        return firstChanged to secondChanged
    }

    private fun broadBodyDifferences(firstLines: List<String>, secondLines: List<String>): Pair<Set<Int>, Set<Int>> {
        var prefix = 0
        while (prefix < firstLines.size && prefix < secondLines.size && firstLines[prefix] == secondLines[prefix]) prefix++
        var firstEnd = firstLines.lastIndex
        var secondEnd = secondLines.lastIndex
        while (firstEnd >= prefix && secondEnd >= prefix && firstLines[firstEnd] == secondLines[secondEnd]) {
            firstEnd--
            secondEnd--
        }
        return (prefix..firstEnd).toSet() to (prefix..secondEnd).toSet()
    }

    private const val DIAGONAL: Byte = 1
    private const val UP: Byte = 2
    private const val LEFT: Byte = 3
    private const val MAX_DIFF_CELLS = 4_000_000L
}
