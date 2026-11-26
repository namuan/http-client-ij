package dev.httpclientij.language

import com.intellij.lexer.LexerBase
import com.intellij.psi.tree.IElementType

class HttpLexer : LexerBase() {
    private var buffer: CharSequence = ""
    private var bufferEnd = 0
    private var tokenStart = 0
    private var tokenEnd = 0
    private var tokenType: IElementType? = null

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
        this.buffer = buffer
        bufferEnd = endOffset
        tokenStart = startOffset
        tokenEnd = startOffset
        advance()
    }

    override fun getState() = 0

    override fun getTokenType() = tokenType

    override fun getTokenStart() = tokenStart

    override fun getTokenEnd() = tokenEnd

    override fun getBufferSequence() = buffer

    override fun getBufferEnd() = bufferEnd

    override fun advance() {
        tokenStart = tokenEnd
        if (tokenStart >= bufferEnd) {
            tokenType = null
            tokenEnd = bufferEnd
            return
        }
        var end = tokenStart
        while (end < bufferEnd && buffer[end] != '\n') end++
        if (end < bufferEnd) end++
        tokenEnd = end
        val contentEnd = if (end > tokenStart && buffer[end - 1] == '\n') end - 1 else end
        val line = buffer.subSequence(tokenStart, contentEnd).toString().trimEnd('\r')
        val trimmed = line.trim()
        tokenType = if (trimmed == "###" || trimmed.startsWith("### ")) HttpTokenTypes.SEPARATOR else HttpTokenTypes.LINE
    }
}
