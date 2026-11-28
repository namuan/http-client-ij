package dev.httpclientij.language

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey

object HttpSyntaxAttributes {
    val REQUEST_METHOD = TextAttributesKey.createTextAttributesKey(
        "HTTP_REQUEST_METHOD",
        DefaultLanguageHighlighterColors.KEYWORD
    )
    val REQUEST_URL = TextAttributesKey.createTextAttributesKey(
        "HTTP_REQUEST_URL",
        DefaultLanguageHighlighterColors.STRING
    )
    val HTTP_VERSION = TextAttributesKey.createTextAttributesKey(
        "HTTP_VERSION",
        DefaultLanguageHighlighterColors.METADATA
    )
    val HEADER_NAME = TextAttributesKey.createTextAttributesKey(
        "HTTP_HEADER_NAME",
        DefaultLanguageHighlighterColors.METADATA
    )
    val HEADER_DELIMITER = TextAttributesKey.createTextAttributesKey(
        "HTTP_HEADER_DELIMITER",
        DefaultLanguageHighlighterColors.OPERATION_SIGN
    )
    val HEADER_VALUE = TextAttributesKey.createTextAttributesKey(
        "HTTP_HEADER_VALUE",
        DefaultLanguageHighlighterColors.STRING
    )
    val COMMENT = TextAttributesKey.createTextAttributesKey(
        "HTTP_COMMENT",
        DefaultLanguageHighlighterColors.LINE_COMMENT
    )
    val SEPARATOR = TextAttributesKey.createTextAttributesKey(
        "HTTP_REQUEST_SEPARATOR",
        DefaultLanguageHighlighterColors.KEYWORD
    )
    val FILE_VARIABLE = TextAttributesKey.createTextAttributesKey(
        "HTTP_FILE_VARIABLE",
        DefaultLanguageHighlighterColors.LOCAL_VARIABLE
    )
    val VARIABLE_REFERENCE = TextAttributesKey.createTextAttributesKey(
        "HTTP_VARIABLE_REFERENCE",
        DefaultLanguageHighlighterColors.INSTANCE_FIELD
    )
}
