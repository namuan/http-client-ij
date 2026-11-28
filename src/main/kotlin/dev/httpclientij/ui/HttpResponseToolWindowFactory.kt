package dev.httpclientij.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import javax.swing.JTabbedPane

class HttpResponseToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val responsePanel = HttpResponsePanel()
        val historyPanel = HttpHistoryPanel(project)
        val tabs = JTabbedPane().apply {
            addTab("Response", responsePanel)
            addTab("History", historyPanel)
            addChangeListener { if (selectedComponent === historyPanel) historyPanel.refresh() }
        }
        val content = ContentFactory.getInstance().createContent(tabs, null, false)
        toolWindow.contentManager.addContent(content)
        project.getService(HttpResponseViewService::class.java).attach(responsePanel)
    }
}
