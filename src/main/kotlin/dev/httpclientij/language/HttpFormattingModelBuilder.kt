package dev.httpclientij.language

import com.intellij.formatting.ASTBlock
import com.intellij.formatting.Alignment
import com.intellij.formatting.Block
import com.intellij.formatting.ChildAttributes
import com.intellij.formatting.FormattingModel
import com.intellij.formatting.FormattingContext
import com.intellij.formatting.FormattingModelBuilder
import com.intellij.formatting.FormattingModelProvider
import com.intellij.formatting.Indent
import com.intellij.formatting.Spacing
import com.intellij.formatting.Wrap
import com.intellij.lang.ASTNode

class HttpFormattingModelBuilder : FormattingModelBuilder {
    override fun createModel(context: FormattingContext): FormattingModel =
        FormattingModelProvider.createFormattingModelForPsiFile(
            context.containingFile,
            HttpFormattingBlock(context.node),
            context.codeStyleSettings
        )
}

private class HttpFormattingBlock(private val node: ASTNode) : ASTBlock {
    override fun getNode() = node

    override fun getTextRange() = node.textRange

    override fun getSubBlocks(): List<Block> = node.getChildren(null).map(::HttpFormattingBlock)

    override fun getWrap(): Wrap? = null

    override fun getIndent(): Indent = Indent.getNoneIndent()

    override fun getAlignment(): Alignment? = null

    override fun getSpacing(child1: Block?, child2: Block): Spacing? = null

    override fun isLeaf() = node.firstChildNode == null

    override fun isIncomplete() = false

    override fun getChildAttributes(newChildIndex: Int) = ChildAttributes(Indent.getNoneIndent(), null)
}
