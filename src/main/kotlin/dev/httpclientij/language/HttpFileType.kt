package dev.httpclientij.language

import com.intellij.openapi.fileTypes.LanguageFileType
import javax.swing.Icon

class HttpFileType : LanguageFileType(HttpLanguage) {
    override fun getName() = "HTTP Request"

    override fun getDescription() = "HTTP request file"

    override fun getDefaultExtension() = "http"

    override fun getIcon(): Icon? = null
}
