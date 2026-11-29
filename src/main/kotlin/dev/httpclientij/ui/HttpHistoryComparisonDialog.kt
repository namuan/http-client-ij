package dev.httpclientij.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.JBColor
import dev.httpclientij.engine.HttpHistoryRecord
import dev.httpclientij.engine.HttpHistoryResponseComparator
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.util.Locale
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextPane
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants

class HttpHistoryComparisonDialog(
    project: Project,
    private val first: HttpHistoryRecord,
    private val second: HttpHistoryRecord
) : DialogWrapper(project) {
    private val difference = HttpHistoryResponseComparator.compare(first, second)

    init {
        title = "Compare HTTP Responses"
        init()
    }

    override fun createCenterPanel(): JComponent {
        val splitPane = JSplitPane(
            JSplitPane.HORIZONTAL_SPLIT,
            responsePane("FIRST", first, FIRST_DIFFERENCE),
            responsePane("SECOND", second, SECOND_DIFFERENCE)
        ).apply {
            resizeWeight = 0.5
            setDividerLocation(0.5)
        }
        return JPanel(BorderLayout(0, 8)).apply {
            preferredSize = Dimension(1080, 680)
            add(JLabel(if (difference.hasDifferences) {
                "Differences are highlighted · first response in red, second in green"
            } else {
                "No differences found"
            }), BorderLayout.NORTH)
            add(splitPane, BorderLayout.CENTER)
        }
    }

    private fun responsePane(
        heading: String,
        record: HttpHistoryRecord,
        differenceColor: Color
    ): JPanel {
        val response = requireNotNull(record.response)
        val pane = JTextPane().apply {
            isEditable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        }
        val normalStyle = SimpleAttributeSet().apply {
            StyleConstants.setFontFamily(this, Font.MONOSPACED)
            StyleConstants.setFontSize(this, 12)
        }
        val differenceStyle = SimpleAttributeSet(normalStyle).apply {
            StyleConstants.setBackground(this, differenceColor)
        }
        val lines = mutableListOf<Pair<String, Boolean>>()
        lines += "Recorded at ${record.recordedAt}" to false
        lines += "${record.request.method} ${record.request.url}" to difference.requestChanged
        lines += "" to false
        lines += "HTTP ${response.statusCode} ${response.statusMessage} · ${response.elapsedMillis} ms" to difference.statusChanged
        response.headers.forEach { header ->
            lines += "${header.name}: ${header.value}" to (header.name.lowercase(Locale.ROOT) in difference.changedHeaderNames)
        }
        lines += "" to false
        val bodyLines = response.bodyPreview.split('\n')
        bodyLines.forEachIndexed { index, line ->
            val changedLines = if (heading == "FIRST") difference.firstChangedBodyLines else difference.secondChangedBodyLines
            lines += line to (index in changedLines)
        }
        lines += "" to false
        lines += "Preview truncated: ${response.bodyTruncated}" to difference.bodyTruncationChanged
        val document = pane.styledDocument
        lines.forEach { (line, changed) ->
            document.insertString(document.length, "$line\n", if (changed) differenceStyle else normalStyle)
        }
        pane.caretPosition = 0
        return JPanel(BorderLayout()).apply {
            add(JLabel("$heading · ${record.request.method} ${record.request.url}"), BorderLayout.NORTH)
            add(JScrollPane(pane), BorderLayout.CENTER)
        }
    }

    private companion object {
        val FIRST_DIFFERENCE = JBColor(Color(255, 226, 226), Color(92, 53, 53))
        val SECOND_DIFFERENCE = JBColor(Color(226, 246, 226), Color(50, 80, 50))
    }
}
