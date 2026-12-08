package org.arend.parser;

import org.arend.ext.error.GeneralError;
import org.arend.ext.error.ListErrorReporter;
import org.arend.ext.module.ModuleLocation;
import org.arend.ext.module.ModulePath;
import org.arend.ext.prettyprinting.doc.DocFactory;
import org.arend.frontend.parser.ArendParser;
import org.arend.frontend.parser.ArendTokenizer;
import org.arend.frontend.parser.TokenKind;
import org.arend.naming.reference.FullModuleReferable;
import org.arend.term.concrete.ConcreteDumper;
import org.arend.term.group.AccessModifier;
import org.arend.term.group.ConcreteGroup;
import org.arend.term.group.ConcreteStatement;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * The corpus and dump format of the parser cross-check (PARSER_PLAN.md): the IntelliJ test
 * {@code ConcreteCrossCheckTest} compares its dumps with the ones written here.
 *
 * <p>Every corpus file gets two dumps: {@code <file>.dump} ({@link ConcreteDumper} output of the parsed group,
 * followed by the reported errors) and {@code <file>.tokens} (the tokens of {@link ArendTokenizer}, one per
 * line as {@code KIND line:column text}, see {@link #TOKEN_CLASSES}). Lines and columns are 1-based and count code points.
 */
public final class ParserDumps {
  public static final String MODULE_KIND = "module";
  public static final String DEF_KIND = "def";
  public static final String EXPR_KIND = "expr";

  private ParserDumps() {}

  /** A corpus file: its name in the dump tree, its text and the entry rule that parses it. */
  public record CorpusFile(String name, Path path, String kind) {
    public String text() throws IOException {
      return Files.readString(path, StandardCharsets.UTF_8);
    }
  }

  /**
   * The corpus: arend-lib sources and tests, the prelude, the IntelliJ test fixtures and, if {@code snippetDir}
   * exists, the snippets collected by {@code ParserSnippetCapture}.
   */
  public static List<CorpusFile> corpus(Path root, Path snippetDir) throws IOException {
    List<CorpusFile> result = new ArrayList<>();
    addTree(result, "arend-lib-src", root.resolve("arend-lib/src"));
    addTree(result, "arend-lib-test", root.resolve("arend-lib/test"));
    addTree(result, "intellij-test", root.resolve("intellij/src/test/resources"));
    Path prelude = root.resolve("lib/Prelude.ard");
    if (Files.isRegularFile(prelude)) {
      result.add(new CorpusFile("prelude/Prelude.ard", prelude, MODULE_KIND));
    }
    if (snippetDir != null && Files.isDirectory(snippetDir)) {
      try (Stream<Path> files = Files.list(snippetDir)) {
        for (Path file : files.sorted().toList()) {
          String name = file.getFileName().toString();
          String kind = name.endsWith("." + EXPR_KIND + ".ard") ? EXPR_KIND : name.endsWith("." + DEF_KIND + ".ard") ? DEF_KIND : MODULE_KIND;
          result.add(new CorpusFile("snippets/" + name, file, kind));
        }
      }
    }
    return result;
  }

  private static void addTree(List<CorpusFile> result, String prefix, Path dir) throws IOException {
    if (!Files.isDirectory(dir)) {
      return;
    }
    try (Stream<Path> files = Files.walk(dir)) {
      for (Path file : files.filter(p -> p.toString().endsWith(".ard") && Files.isRegularFile(p)).sorted().toList()) {
        result.add(new CorpusFile(prefix + "/" + dir.relativize(file).toString().replace('\\', '/'), file, MODULE_KIND));
      }
    }
  }

  public static ModuleLocation moduleOf(CorpusFile file) {
    String name = file.name().substring(0, file.name().length() - ".ard".length());
    return new ModuleLocation("corpus", ModuleLocation.LocationKind.SOURCE, new ModulePath(Arrays.asList(name.split("/"))));
  }

  public static String formatErrors(List<GeneralError> errors) {
    StringBuilder builder = new StringBuilder();
    builder.append("errors: ").append(errors.size()).append('\n');
    for (GeneralError error : errors) {
      Object cause = error.getCause();
      builder.append("  ").append(error.level).append(' ')
        .append(cause instanceof org.arend.error.SourcePosition pos ? pos.line + ":" + pos.column : String.valueOf(cause))
        .append(' ').append(error.message.replace("\n", "\\n")).append('\n');
    }
    return builder.toString();
  }

  /** Parses a corpus file with {@link ArendParser} and returns its {@code .dump} text. */
  public static String dump(CorpusFile file) throws IOException {
    return dump(file, file.text());
  }

  /** Parses {@code text} with {@link ArendParser} as if it were the text of {@code file}. */
  public static String dump(CorpusFile file, String text) {
    ModuleLocation module = moduleOf(file);
    ListErrorReporter errorReporter = new ListErrorReporter();
    String tree;
    try {
      ArendParser parser = new ArendParser(text, module, errorReporter);
      Object result = switch (file.kind()) {
        case EXPR_KIND -> parser.parseExpression();
        case DEF_KIND -> {
          List<ConcreteStatement> statements = new ArrayList<>(1);
          ConcreteGroup fileGroup = new ConcreteGroup(DocFactory.nullDoc(), new FullModuleReferable(module), null, statements, Collections.emptyList(), Collections.emptyList());
          yield parser.parseDefinition(AccessModifier.PUBLIC, fileGroup, null);
        }
        default -> parser.parseStatements();
      };
      tree = result == null ? "null\n" : ConcreteDumper.dump(result);
    } catch (RuntimeException e) {
      tree = "exception: " + e.getClass().getSimpleName() + "\n";
    }
    return tree + formatErrors(errorReporter.getErrorList());
  }

  /** Lexes a text with {@link ArendTokenizer} and returns its {@code .tokens} text. */
  public static String tokens(String text) {
    ArendTokenizer.Tokens tokens = ArendTokenizer.tokenize(text, null);
    StringBuilder builder = new StringBuilder();
    for (int i = 0; tokens.kind(i) != TokenKind.EOF; i++) {
      String kind = tokens.kind(i).name();
      if (!TOKEN_CLASSES.contains(kind)) {
        kind = "T";
      }
      builder.append(kind).append(' ').append(tokens.line(i)).append(':').append(tokens.column(i) + 1)
        .append(' ').append(tokens.text(i).replace("\n", "\\n")).append('\n');
    }
    return builder.toString();
  }

  /**
   * Token kinds that are written as such in {@code .tokens} files; every other token (keywords and punctuation) is
   * written as {@code T}, since its text determines it. The IntelliJ cross-check maps the JFlex kinds to these names.
   */
  public static final Set<String> TOKEN_CLASSES = Set.of("ID", "INFIX", "POSTFIX", "NUMBER", "NEGATIVE_NUMBER", "STRING", "INCOMPLETE_STRING",
    "UNIVERSE", "TRUNCATED_UNIVERSE", "SET", "CAT_UNIVERSE", "INVALID_KEYWORD", "ERROR_CHAR");

  public static void write(Path file, String text) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }
}
