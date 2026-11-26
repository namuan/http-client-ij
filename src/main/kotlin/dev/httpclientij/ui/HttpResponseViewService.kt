package dev.httpclientij.ui

import com.intellij.openapi.components.Service

@Service(Service.Level.PROJECT)
class HttpResponseViewService {
    private var panel: HttpResponsePanel? = null
    private var lastResult = "Run a request to see its response."

    fun attach(panel: HttpResponsePanel) {
        this.panel = panel
        panel.showResult(lastResult)
    }

    fun showResult(text: String) {
        lastResult = text
        panel?.showResult(text)
    }
}
