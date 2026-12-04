package dev.httpclientij.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import dev.httpclientij.engine.HttpExecutionService
import javax.swing.JTabbedPane

class HttpResponseToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val responsePanel = HttpResponsePanel { project.getService(HttpExecutionService::class.java).savedBodyDirectory() }
        val responseView = project.getService(HttpResponseViewService::class.java)
        val tabs = JTabbedPane()
        val historyPanel = HttpHistoryPanel(project) { text ->
            responseView.showResult(text)
            tabs.selectedComponent = responsePanel
            toolWindow.show {}
        }
        tabs.addTab("Response", responsePanel)
        tabs.addTab("History", historyPanel)
        tabs.addChangeListener { if (tabs.selectedComponent === historyPanel) historyPanel.refresh() }
        val content = ContentFactory.getInstance().createContent(tabs, null, false)
        toolWindow.contentManager.addContent(content)
        responseView.attach(responsePanel)
    }
}
