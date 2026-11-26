package dev.httpclientij.language

import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IFileElementType

object HttpTokenTypes {
    val FILE = IFileElementType(HttpLanguage)
    val REQUEST = IElementType("HTTP_REQUEST", HttpLanguage)
    val SEPARATOR = IElementType("HTTP_REQUEST_SEPARATOR", HttpLanguage)
    val LINE = IElementType("HTTP_LINE", HttpLanguage)
}
