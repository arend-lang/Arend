package org.arend.parser;

import org.junit.Test;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Writes the golden dumps of the parser cross-check (PARSER_PLAN.md) with the CLI parser: a {@code .dump} and a
 * {@code .tokens} file for every corpus file (see {@link ParserDumps}), which {@code :intellij:parserCrossCheck} compares
 * with the trees that PSI and {@code ConcreteBuilder} build. Run with
 * <pre>./gradlew parserGoldenDump</pre>
 * The output directory is {@code build/parser-dumps/cli} (property {@code arend.parser.dumps}); snippets are read
 * from {@code build/parser-dumps/snippets} (property {@code arend.parser.snippets}), which
 * <pre>./gradlew :test -Darend.parser.capture=$PWD/build/parser-dumps/snippets</pre> fills.
 */
public class ParserGoldenDumpTest {
  static Path dumpRoot() {
    return Paths.get(System.getProperty("arend.parser.dumps", "build/parser-dumps")).toAbsolutePath();
  }

  static Path snippetDir() {
    String dir = System.getProperty("arend.parser.snippets");
    return dir != null ? Paths.get(dir) : dumpRoot().resolve("snippets");
  }

  @Test
  public void writeGoldenDumps() throws Exception {
    Path out = dumpRoot().resolve("cli");
    List<ParserDumps.CorpusFile> corpus = ParserDumps.corpus(Paths.get("").toAbsolutePath(), snippetDir());
    long start = System.nanoTime();
    for (ParserDumps.CorpusFile file : corpus) {
      ParserDumps.write(out.resolve(file.name() + ".dump"), ParserDumps.dump(file));
      ParserDumps.write(out.resolve(file.name() + ".tokens"), ParserDumps.tokens(file.text()));
    }
    System.out.println("[parser-dumps] " + corpus.size() + " files in " + (System.nanoTime() - start) / 1_000_000 + " ms -> " + out);
  }
}
