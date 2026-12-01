package dev.httpclientij.action

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import dev.httpclientij.language.OpenApiOperation
import dev.httpclientij.language.OpenApiRequestGenerator
import dev.httpclientij.language.OpenApiSpecService

class GenerateOpenApiHttpRequestAction : AnAction(), DumbAware {
    override fun update(event: AnActionEvent) {
        event.presentation.isEnabled = event.project != null && event.getData(CommonDataKeys.EDITOR) != null
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return
        val operations = project.getService(OpenApiSpecService::class.java).operations()
            .sortedWith(compareBy(OpenApiOperation::method, OpenApiOperation::path))
        if (operations.isEmpty()) {
            Messages.showInfoMessage(
                project,
                "No configured OpenAPI operations were found.",
                "Generate HTTP Request From OpenAPI"
            )
            return
        }
        val labels = operations.map { operation ->
            val server = operation.servers.firstOrNull().orEmpty()
            "${operation.method} ${operation.path} — $server"
        }
        JBPopupFactory.getInstance()
            .createPopupChooserBuilder(labels)
            .setTitle("Generate HTTP Request From OpenAPI")
            .setItemChosenCallback { label ->
                val operation = operations.getOrNull(labels.indexOf(label)) ?: return@setItemChosenCallback
                insertRequest(project, editor, OpenApiRequestGenerator.generate(operation))
            }
            .createPopup()
            .showInBestPositionFor(editor)
    }

    private fun insertRequest(
        project: com.intellij.openapi.project.Project,
        editor: com.intellij.openapi.editor.Editor,
        request: String
    ) {
        val document = editor.document
        val offset = editor.caretModel.offset
        val insertion = OpenApiRequestGenerator.insertionAt(document.text, offset, request)
        WriteCommandAction.runWriteCommandAction(project) {
            document.insertString(offset, insertion)
            editor.caretModel.moveToOffset(offset + insertion.length)
        }
    }
}
