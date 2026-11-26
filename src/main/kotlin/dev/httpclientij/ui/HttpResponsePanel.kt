package dev.httpclientij.ui

import java.awt.BorderLayout
import java.awt.Font
import javax.swing.BorderFactory
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea

class HttpResponsePanel : JPanel(BorderLayout()) {
    private val output = JTextArea("Run a request to see its response.").apply {
        isEditable = false
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        lineWrap = false
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
    }

    init {
        add(JScrollPane(output), BorderLayout.CENTER)
    }

    fun showResult(text: String) {
        output.text = text
        output.caretPosition = 0
    }
}
