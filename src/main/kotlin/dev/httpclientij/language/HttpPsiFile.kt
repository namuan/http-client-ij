package dev.httpclientij.language

import com.intellij.extapi.psi.PsiFileBase
import com.intellij.psi.FileViewProvider

class HttpPsiFile(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, HttpLanguage) {
    override fun getFileType() = HttpFileType()

    override fun toString() = "HTTP Request File"
}
