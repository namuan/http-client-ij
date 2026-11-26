package dev.httpclientij.action

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import dev.httpclientij.engine.HttpExecutionService

class CancelHttpRequestAction : AnAction() {
    override fun actionPerformed(event: AnActionEvent) {
        event.project?.getService(HttpExecutionService::class.java)?.cancel()
    }
}
