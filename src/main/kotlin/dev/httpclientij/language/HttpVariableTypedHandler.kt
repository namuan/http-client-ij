package dev.httpclientij.language

import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile

class HttpVariableTypedHandler : TypedHandlerDelegate() {
    override fun charTyped(charTyped: Char, project: Project, editor: Editor, file: PsiFile): Result {
        val offset = editor.caretModel.offset
        if (file.language == HttpLanguage && HttpVariableAutoPopupTrigger.shouldSchedule(file.text, offset, charTyped)) {
            AutoPopupController.getInstance(project).scheduleAutoPopup(editor)
        }
        return Result.CONTINUE
    }
}

internal object HttpVariableAutoPopupTrigger {
    fun shouldSchedule(source: String, offset: Int, charTyped: Char): Boolean =
        charTyped == '{' &&
            offset >= 2 &&
            source.substring(offset - 2, offset) == "{{" &&
            HttpVariableCompletionContextDetector.detect(source, offset) != null
}
