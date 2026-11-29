package org.arend.formatting

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.codeStyle.CodeStyleManager

class ArendDocCommentReformatTest : ArendFormatterTestBase() {
    fun testDocCommentReformat1() = checkReformat(
        "{- |\n" +
                " - * item1\n" +
                " -  1. item12\n" +
                " - -}",
        "{- |\n" +
                " - * item1\n" +
                " -   1. item12\n" +
                " - -}")

    fun testDocCommentReformat2() = checkReformat(
        "{- |\n" +
                " - * item1\n" +
                " -  1. item12\n" +
                " -    + item123\n" +
                " - -}",
        "{- |\n" +
                " - * item1\n" +
                " -   1. item12\n" +
                " -     + item123\n" +
                " - -}")

    fun testDocCommentReformat3() = checkReformat(
        "{- |\n" +
                " - * item1\n" +
                " -  1. item12\n" +
                " -    + item123\n" +
                " -   2. item22\n" +
                " -    3. item221\n" +
                " - -}",
        "{- |\n" +
                " - * item1\n" +
                " -   1. item12\n" +
                " -     + item123\n" +
                " -   2. item22\n" +
                " -     3. item221\n" +
                " - -}")

    /**
     * Reformats through the PSI, as refactorings and intentions do, rather than through the document as the
     * editor action does: the whitespace inside a doc comment is not made of `WHITE_SPACE` leaves, and the PSI
     * path used to insert a new line there instead of re-indenting the old one, shifting every later change.
     */
    private fun checkPsiReformat(code: String, resultingContent: String) {
        InlineFile(code.trimIndent())
        WriteCommandAction.runWriteCommandAction(project) { CodeStyleManager.getInstance(project).reformat(myFixture.file) }
        myFixture.checkResult(resultingContent.trimIndent(), true)
    }

    fun testPsiReformatClosingBrace() = checkPsiReformat(
        "\\func f => 0\n" +
                "  \\where {\n" +
                "    {- | {F} foo\n" +
                "     -   bar\n" +
                "    -}\n" +
                "    \\func g => 0\n" +
                "  }",
        "\\func f => 0\n" +
                "  \\where {\n" +
                "    {- | {F} foo\n" +
                "     -   bar\n" +
                "     -}\n" +
                "    \\func g => 0\n" +
                "  }")

    fun testPsiReformatDashLine() = checkPsiReformat(
        "{- | foo\n" +
                "   - bar\n" +
                " -}\n" +
                "\\func f => 0",
        "{- | foo\n" +
                " - bar\n" +
                " -}\n" +
                "\\func f => 0")

    // A change inside the comment must not shift the changes after it.
    fun testPsiReformatAfterDocComment() = checkPsiReformat(
        "{- | foo\n" +
                "-}\n" +
                "\\func f  =>  0",
        "{- | foo\n" +
                " -}\n" +
                "\\func f => 0")
}
