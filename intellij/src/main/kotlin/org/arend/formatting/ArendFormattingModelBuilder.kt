package org.arend.formatting

import com.intellij.formatting.FormattingContext
import com.intellij.formatting.FormattingModel
import com.intellij.formatting.FormattingModelBuilder
import com.intellij.formatting.Indent
import com.intellij.lang.ASTNode
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.formatter.FormattingDocumentModelImpl
import com.intellij.psi.formatter.PsiBasedFormattingModel
import com.intellij.psi.impl.source.tree.TreeElement
import com.intellij.psi.impl.source.tree.TreeUtil
import org.arend.ArendLanguage
import org.arend.formatting.block.AbstractArendBlock
import org.arend.formatting.block.SimpleArendBlock
import org.arend.parser.ParserMixin.DOC_COMMENT

class ArendFormattingModelBuilder: FormattingModelBuilder {
    override fun createModel(formattingContext: FormattingContext): FormattingModel {
        val containingFile = formattingContext.psiElement.containingFile
        val documentModel = if (containingFile != null) FormattingDocumentModelImpl.createOn(containingFile) else null
        val tree = TreeUtil.getFileElement(containingFile.node as TreeElement)
        val arendSettings = formattingContext.codeStyleSettings.getCommonSettings(ArendLanguage.INSTANCE)
        return ArendFormattingModel(containingFile, SimpleArendBlock(tree, arendSettings, null, null, Indent.getNoneIndent(), null), documentModel)
    }
}

/**
 * The doc comment blocks ([SimpleArendBlock.DocCommentBlock]) split a doc comment at offsets of its text, so
 * the whitespace between them lies inside the comment and is made of doc tokens (`DOC_NEXT_LINE`,
 * `DOC_NEWLINE`, ...), not of `WHITE_SPACE` leaves. The editor's reformat edits the document by range and
 * handles that fine, but the PSI-based one (`CodeStyleManager.reformat(psi)`, used by refactorings, intentions
 * and code that reformats what it inserts) finds no whitespace leaf to replace there and *inserts* a new one
 * instead: re-indenting the closing `-}` of a block doc comment kept the old line and added a new one. The
 * text then grows by more than the formatter accounts for, and every later change in the file lands that
 * many characters early, cutting into tokens (`\Cat` became `\C` + newline + `t`).
 *
 * So the whitespace inside a doc comment is replaced by rebuilding the comment from its own text.
 */
private class ArendFormattingModel(private val file: PsiFile, rootBlock: AbstractArendBlock, documentModel: FormattingDocumentModelImpl?) :
    PsiBasedFormattingModel(file, rootBlock, documentModel) {

    override fun replaceWithPsiInLeaf(textRange: TextRange, whiteSpace: String, leafElement: ASTNode): String? {
        val docComment = enclosingDocComment(leafElement, textRange)
            ?: return super.replaceWithPsiInLeaf(textRange, whiteSpace, leafElement)
        val start = docComment.startOffset
        val text = docComment.text
        val newText = text.substring(0, textRange.startOffset - start) + whiteSpace + text.substring(textRange.endOffset - start)
        CodeStyleManager.getInstance(file.project).performActionWithFormatterDisabled {
            docComment.treeParent.replaceChild(docComment, DOC_COMMENT.createNode(newText)!!)
        }
        return whiteSpace
    }

    /** The doc comment that strictly contains [textRange], i.e. that the whitespace lies inside of. */
    private fun enclosingDocComment(leaf: ASTNode, textRange: TextRange): ASTNode? {
        var node: ASTNode? = leaf
        while (node != null && node.elementType != DOC_COMMENT) node = node.treeParent
        if (node == null) return null
        val range = node.textRange
        return if (range.startOffset < textRange.startOffset && textRange.endOffset < range.endOffset) node else null
    }
}
