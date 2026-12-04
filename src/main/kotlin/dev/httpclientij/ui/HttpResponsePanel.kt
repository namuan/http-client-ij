package dev.httpclientij.ui

import java.awt.BorderLayout
import java.awt.Desktop
import java.awt.FlowLayout
import java.awt.Font
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea

class HttpResponsePanel(private val bodyDirectory: () -> Path? = { null }) : JPanel(BorderLayout()) {
    private val openBodyFiles = JButton("Open Body Files Folder").apply {
        addActionListener {
            val directory = bodyDirectory() ?: return@addActionListener
            val opened = runCatching {
                Desktop.getDesktop().open(directory.toFile())
            }
            if (opened.isFailure) {
                JOptionPane.showMessageDialog(this@HttpResponsePanel, "Open this folder in your file manager:\n$directory")
            }
        }
    }
    private val output = JTextArea("Run a request to see its response.").apply {
        isEditable = false
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        lineWrap = false
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
    }

    private val actions = JPanel(FlowLayout(FlowLayout.LEADING)).apply {
        add(openBodyFiles)
        isVisible = false
    }

    init {
        add(actions, BorderLayout.NORTH)
        add(JScrollPane(output), BorderLayout.CENTER)
    }

    fun showResult(text: String) {
        output.text = text
        output.caretPosition = 0
        actions.isVisible = bodyDirectory()?.let { Files.isDirectory(it) } == true
    }
}
