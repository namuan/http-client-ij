package dev.httpclientij.action

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import dev.httpclientij.core.HttpBodyFormatResult
import dev.httpclientij.core.HttpRequestBodyFormatter
import dev.httpclientij.language.HttpFileType

class FormatHttpRequestBodyAction : AnAction(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val isHttpFile = event.getData(CommonDataKeys.PSI_FILE)?.fileType is HttpFileType
        event.presentation.isEnabledAndVisible = event.project != null &&
            event.getData(CommonDataKeys.EDITOR) != null && isHttpFile
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return
        when (val result = HttpRequestBodyFormatter.formatAt(editor.document.text, editor.caretModel.offset)) {
            is HttpBodyFormatResult.Formatted -> {
                val currentBody = editor.document.getText(com.intellij.openapi.util.TextRange(result.startOffset, result.endOffset))
                if (currentBody == result.body) return
                WriteCommandAction.runWriteCommandAction(project) {
                    editor.document.replaceString(result.startOffset, result.endOffset, result.body)
                }
            }
            is HttpBodyFormatResult.Failure -> Messages.showInfoMessage(project, result.message, "Format HTTP Request Body")
        }
    }
}
