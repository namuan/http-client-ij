package dev.httpclientij.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import dev.httpclientij.engine.HttpExecutionService
import dev.httpclientij.engine.HttpHistoryEntry
import dev.httpclientij.engine.HttpHistoryRecord
import dev.httpclientij.engine.HttpHistoryReplayPreparation
import dev.httpclientij.engine.HttpHistoryReplayPreparer
import dev.httpclientij.engine.HttpHistoryResponseComparator
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Font
import java.awt.FlowLayout
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

class HttpHistoryPanel(
    private val project: Project,
    private val showReplayResult: (String) -> Unit
) : JPanel(BorderLayout()) {
    private val filterField = JTextField().apply {
        toolTipText = "Search request history"
    }
    private val listModel = DefaultListModel<HttpHistoryEntry>()
    private val historyList = JList(listModel)
    private val replayButton = JButton("Replay").apply {
        isEnabled = false
        addActionListener { replaySelected() }
    }
    private val compareButton = JButton("Compare").apply {
        toolTipText = "Select exactly two history records with responses"
        isEnabled = false
        addActionListener { compareSelected() }
    }
    private val detailArea = JTextArea().apply {
        isEditable = false
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        lineWrap = false
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
    }
    private var entries = emptyList<HttpHistoryEntry>()

    init {
        val searchBar = JPanel(BorderLayout(8, 0)).apply {
            border = BorderFactory.createEmptyBorder(6, 6, 4, 6)
            add(JLabel("Search"), BorderLayout.WEST)
            add(filterField, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                add(replayButton)
                add(compareButton)
                add(JButton("Refresh").apply { addActionListener { refresh() } })
            }, BorderLayout.EAST)
        }
        val warning = JLabel("Ctrl/Cmd-click two responses to compare. Body previews may be sensitive; headers are redacted.").apply {
            border = BorderFactory.createEmptyBorder(0, 8, 6, 8)
        }
        val header = JPanel(BorderLayout()).apply {
            add(searchBar, BorderLayout.CENTER)
            add(warning, BorderLayout.SOUTH)
        }
        historyList.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        historyList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean
            ): Component {
                val label = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus) as JLabel
                val entry = value as? HttpHistoryEntry
                label.text = entry?.let(::listLabel).orEmpty()
                label.toolTipText = entry?.record?.request?.url
                return label
            }
        }
        historyList.addListSelectionListener { event ->
            val selected = historyList.selectedValuesList
            replayButton.isEnabled = selected.size == 1
            compareButton.isEnabled = selected.size == 2 && selected.all { it.record.response != null }
            if (!event.valueIsAdjusting) showSelection()
        }
        filterField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(event: DocumentEvent) = applyFilter()
            override fun removeUpdate(event: DocumentEvent) = applyFilter()
            override fun changedUpdate(event: DocumentEvent) = applyFilter()
        })
        val splitPane = JSplitPane(
            JSplitPane.HORIZONTAL_SPLIT,
            JScrollPane(historyList),
            JScrollPane(detailArea)
        ).apply {
            resizeWeight = 0.35
            dividerLocation = 340
        }
        add(header, BorderLayout.NORTH)
        add(splitPane, BorderLayout.CENTER)
        showEmptyState("Loading request history…")
        refresh()
    }

    fun refresh() {
        project.getService(HttpExecutionService::class.java).loadHistory { loaded ->
            entries = loaded
            applyFilter()
        }
    }

    private fun applyFilter() {
        val selectedPaths = historyList.selectedValuesList.map { it.path }
        val query = filterField.text.trim().lowercase()
        val matches = entries.filter { entry ->
            query.isEmpty() || searchableText(entry).contains(query)
        }
        listModel.clear()
        matches.forEach(listModel::addElement)
        val selectedIndices = matches.indices.filter { matches[it].path in selectedPaths }
        if (selectedIndices.isNotEmpty()) {
            selectedIndices.forEach { historyList.addSelectionInterval(it, it) }
            historyList.ensureIndexIsVisible(selectedIndices.first())
        } else if (matches.isNotEmpty()) {
            historyList.selectedIndex = 0
            historyList.ensureIndexIsVisible(0)
        } else {
            showEmptyState(if (entries.isEmpty()) "No request history found." else "No history matches this search.")
        }
    }

    private fun replaySelected() {
        val record = historyList.selectedValuesList.singleOrNull()?.record ?: return
        when (val prepared = HttpHistoryReplayPreparer.prepare(record)) {
            is HttpHistoryReplayPreparation.Failure -> Messages.showErrorDialog(project, prepared.message, "Cannot Replay Request")
            is HttpHistoryReplayPreparation.Ready -> {
                val omittedNotice = if (prepared.omittedRedactedHeaders == 0) {
                    ""
                } else {
                    "\n\n${prepared.omittedRedactedHeaders} redacted header(s) will be omitted."
                }
                val confirmation = Messages.showYesNoDialog(
                    project,
                    "Replay ${prepared.request.method} ${prepared.request.url}? This may repeat side effects.$omittedNotice",
                    "Replay HTTP Request",
                    Messages.getQuestionIcon()
                )
                if (confirmation == Messages.YES) {
                    project.getService(HttpExecutionService::class.java)
                        .replayHistoryRequest(prepared.request, showReplayResult)
                }
            }
        }
    }

    private fun compareSelected() {
        val selected = historyList.selectedValuesList
        if (selected.size != 2 || selected.any { it.record.response == null }) return
        detailArea.text = HttpHistoryResponseComparator.compare(selected[0].record, selected[1].record)
        detailArea.caretPosition = 0
    }

    private fun showSelection() {
        val selected = historyList.selectedValuesList
        when (selected.size) {
            0 -> showEmptyState("Select a request to inspect its history record.")
            1 -> detailArea.text = formatRecord(selected.single().record)
            2 -> if (selected.all { it.record.response != null }) {
                showEmptyState("Two responses selected. Choose Compare to inspect their differences.")
            } else {
                showEmptyState("Both selected records must have responses to compare.")
            }
            else -> showEmptyState("Select one record to inspect or exactly two responses to compare.")
        }
        detailArea.caretPosition = 0
    }

    private fun showEmptyState(message: String) {
        detailArea.text = message
    }

    private fun listLabel(entry: HttpHistoryEntry): String {
        val request = entry.record.request
        val result = entry.record.response?.let { "${it.statusCode} ${it.statusMessage}" }
            ?: entry.record.error?.let { "Error" }
            ?: "No response"
        return "${entry.record.recordedAt} · ${request.method} ${request.url} · $result"
    }

    private fun searchableText(entry: HttpHistoryEntry): String {
        val record = entry.record
        return buildString {
            append(record.recordedAt).append(' ')
            append(record.request.name.orEmpty()).append(' ')
            append(record.request.method).append(' ')
            append(record.request.url).append(' ')
            record.request.headers.forEach { append(it.name).append(' ').append(it.value).append(' ') }
            append(record.request.bodyPreview.orEmpty()).append(' ')
            record.response?.let { response ->
                append(response.statusCode).append(' ').append(response.statusMessage).append(' ')
                response.headers.forEach { append(it.name).append(' ').append(it.value).append(' ') }
                append(response.bodyPreview.orEmpty()).append(' ')
            }
            append(record.error.orEmpty())
        }.lowercase()
    }

    private fun formatRecord(record: HttpHistoryRecord): String = buildString {
        append("RECORDED AT\n-----------\n").append(record.recordedAt)
        append("\n\nREQUEST\n-------\n")
        record.request.name?.let { append("Name: ").append(it).append('\n') }
        append(record.request.method).append(' ').append(record.request.url)
        record.request.httpVersion?.let { append(' ').append(it) }
        append('\n')
        record.request.headers.forEach { append(it.name).append(": ").append(it.value).append('\n') }
        record.request.bodyPreview?.let {
            append('\n').append(it)
            if (record.request.bodyTruncated) append("\n\n[Request body preview truncated]")
        }
        append("\n\nRESPONSE\n--------\n")
        record.response?.let { response ->
            append("HTTP ").append(response.statusCode).append(' ').append(response.statusMessage)
                .append(" · ").append(response.elapsedMillis).append(" ms\n")
            response.headers.forEach { append(it.name).append(": ").append(it.value).append('\n') }
            append('\n').append(response.bodyPreview)
            if (response.bodyTruncated) append("\n\n[Response body preview truncated]")
        } ?: append(record.error ?: "No response recorded.")
        if (record.assertions.isNotEmpty()) {
            append("\n\nASSERTIONS\n----------\n")
            record.assertions.forEach { assertion ->
                append(if (assertion.passed) "PASS " else "FAIL ")
                    .append(assertion.expression)
                assertion.detail?.let { append(" — ").append(it) }
                append('\n')
            }
        }
    }
}
