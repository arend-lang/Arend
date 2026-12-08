package org.arend.parser

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.TokenType
import com.intellij.psi.util.PsiTreeUtil
import org.arend.ArendTestBase
import org.arend.error.SourcePosition
import org.arend.ext.error.GeneralError
import org.arend.ext.error.ListErrorReporter
import org.arend.ext.module.ModuleLocation
import org.arend.ext.module.ModulePath
import org.arend.lexer.ArendLexerAdapter
import org.arend.psi.ArendFile
import org.arend.psi.AREND_COMMENTS
import org.arend.term.abs.ConcreteBuilder
import org.arend.term.concrete.ConcreteDumper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The IntelliJ side of the parser cross-check (PARSER_PLAN.md).
 *
 * For every module of the corpus that `ParserGoldenDumpTest` (root project, `./gradlew parserGoldenDump`) dumps with
 * the CLI parser, it parses the text into PSI, converts it with [ConcreteBuilder.convertGroup] and writes the same
 * `.dump` and `.tokens` files to `build/parser-dumps/intellij`, so that
 *
 *   diff -r build/parser-dumps/cli build/parser-dumps/intellij
 *
 * lists the divergences between the two front ends. Positions are the start offsets of PSI elements, as 1-based
 * line and code-point column. Errors are the PSI error elements followed by those of [ConcreteBuilder].
 *
 * Run with `./gradlew :intellij:parserCrossCheck`. Snippets of kinds `expr` and `def` are skipped (they are not
 * modules).
 */
class ConcreteCrossCheckTest : ArendTestBase() {
    fun testCrossCheck() {
        val root = locateRoot() ?: run {
            println("[cross-check] skipped: repository root not found (cwd=${Paths.get("").toAbsolutePath()})")
            return
        }
        val dumps = System.getProperty("arend.parser.dumps")?.let { Paths.get(it) } ?: root.resolve("build/parser-dumps")
        val out = dumps.resolve("intellij")
        val corpus = corpus(root, dumps.resolve("snippets"))
        var failures = 0
        for ((name, path) in corpus) {
            val text = Files.readString(path)
            val psi = myFixture.addFileToProject("corpus/$name", text) as ArendFile
            val dump = try {
                runReadAction { dump(name, psi, text) }
            } catch (e: Throwable) {
                failures++
                "exception: ${e.javaClass.simpleName}\n"
            }
            write(out.resolve("$name.dump"), dump)
            write(out.resolve("$name.tokens"), tokens(text))
        }
        println("[cross-check] ${corpus.size} files, $failures exceptions -> $out")
    }

    private fun dump(name: String, file: ArendFile, text: String): String {
        val lines = LineIndex(text)
        val errorReporter = ListErrorReporter()
        val group = ConcreteBuilder.convertGroup(file, moduleOf(name), errorReporter)
        val tree = ConcreteDumper.dump(group) { data -> if (data is PsiElement) lines.position(data.textRange.startOffset) else null }
        val errors = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement::class.java)
        val builder = StringBuilder(tree)
        builder.append("errors: ").append(errors.size + errorReporter.errorList.size).append('\n')
        for (error in errors) {
            builder.append("  ERROR ").append(lines.position(error.textRange.startOffset)).append(' ')
                .append(error.errorDescription.replace("\n", "\\n")).append('\n')
        }
        for (error in errorReporter.errorList) {
            builder.append("  ").append(error.level).append(' ').append(causePosition(error, lines)).append(' ')
                .append(error.message.replace("\n", "\\n")).append('\n')
        }
        return builder.toString()
    }

    private fun causePosition(error: GeneralError, lines: LineIndex): String = when (val cause = error.cause) {
        is PsiElement -> lines.position(cause.textRange.startOffset)
        is SourcePosition -> "${cause.line}:${cause.column}"
        else -> cause.toString()
    }

    /** The token stream in the format of `ParserDumps.tokens`. */
    private fun tokens(text: String): String {
        val lines = LineIndex(text)
        val lexer = ArendLexerAdapter()
        lexer.start(text)
        val builder = StringBuilder()
        while (true) {
            val type = lexer.tokenType ?: break
            if (type != TokenType.WHITE_SPACE && !AREND_COMMENTS.contains(type)) {
                val kind = when (val name = type.toString()) {
                    "INVALID_KW" -> "INVALID_KEYWORD"
                    "BAD_CHARACTER" -> "ERROR_CHAR"
                    in TOKEN_CLASSES -> name
                    else -> "T"
                }
                builder.append(kind).append(' ').append(lines.position(lexer.tokenStart)).append(' ')
                    .append(text.substring(lexer.tokenStart, lexer.tokenEnd).replace("\n", "\\n")).append('\n')
            }
            lexer.advance()
        }
        return builder.toString()
    }

    private class LineIndex(private val text: String) {
        private val starts = ArrayList<Int>().apply {
            add(0)
            text.forEachIndexed { i, c -> if (c == '\n') add(i + 1) }
        }

        fun position(offset: Int): String {
            var line = starts.binarySearch(offset)
            if (line < 0) line = -line - 2
            return "${line + 1}:${text.codePointCount(starts[line], offset) + 1}"
        }
    }

    companion object {
        /** Must agree with `ParserDumps.TOKEN_CLASSES`. */
        private val TOKEN_CLASSES = setOf("ID", "INFIX", "POSTFIX", "NUMBER", "NEGATIVE_NUMBER", "STRING", "INCOMPLETE_STRING",
            "UNIVERSE", "TRUNCATED_UNIVERSE", "SET", "CAT_UNIVERSE", "INVALID_KEYWORD", "ERROR_CHAR")

        private fun locateRoot(): Path? =
            listOf(".", "..").map { Paths.get(it).toAbsolutePath().normalize() }
                .firstOrNull { Files.isDirectory(it.resolve("arend-lib/src")) && Files.isRegularFile(it.resolve("lib/Prelude.ard")) }

        /** Must agree with `ParserDumps.moduleOf`. */
        private fun moduleOf(name: String) =
            ModuleLocation("corpus", ModuleLocation.LocationKind.SOURCE, ModulePath(name.removeSuffix(".ard").split('/')))

        /** Must agree with `ParserDumps.corpus`, except that only modules are included. */
        private fun corpus(root: Path, snippets: Path): List<Pair<String, Path>> {
            val result = ArrayList<Pair<String, Path>>()
            fun addTree(prefix: String, dir: Path) {
                if (!Files.isDirectory(dir)) return
                Files.walk(dir).use { stream ->
                    stream.filter { it.toString().endsWith(".ard") && Files.isRegularFile(it) }.sorted().forEach {
                        result.add("$prefix/${dir.relativize(it).toString().replace('\\', '/')}" to it)
                    }
                }
            }
            addTree("arend-lib-src", root.resolve("arend-lib/src"))
            addTree("arend-lib-test", root.resolve("arend-lib/test"))
            addTree("intellij-test", root.resolve("intellij/src/test/resources"))
            root.resolve("lib/Prelude.ard").takeIf { Files.isRegularFile(it) }?.let { result.add("prelude/Prelude.ard" to it) }
            if (Files.isDirectory(snippets)) {
                Files.list(snippets).use { stream ->
                    stream.sorted().filter { it.fileName.toString().endsWith(".module.ard") }.forEach {
                        result.add("snippets/${it.fileName}" to it)
                    }
                }
            }
            return result
        }

        private fun write(file: Path, text: String) {
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }
    }
}
