package org.arend.parser;

import org.arend.frontend.parser.ArendTokenizer;
import org.arend.frontend.parser.TokenKind;
import org.junit.Test;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.*;

import static org.junit.Assert.assertTrue;

/**
 * Robustness of the parser: corpus files are mutated by deleting, duplicating and inserting random tokens. On every
 * mutant the parser must terminate within a time limit and must not throw. (Until the ANTLR parser was removed, this
 * test also required the same errors and trees as ANTLR; see PARSER_PLAN.md.) Failures are written to
 * {@code build/parser-dumps/fuzz-failures.txt}. Run with
 * <pre>./gradlew parserFuzz [-Darend.parser.fuzz.seed=n] [-Darend.parser.fuzz.mutants=n]</pre>
 */
public class ParserFuzzTest {
  private static final String[] INSERTED = {
    "(", ")", "{", "}", "{?", ",", ".", "|", ":", ":+", "->", "=>", "_", "__", "x", "+", "0", "-1", "\"s\"",
    "\\func", "\\data", "\\class", "\\where", "\\with", "\\elim", "\\cowith", "\\case", "\\let", "\\in", "\\lam",
    "\\Pi", "\\Sigma", "\\new", "\\Type", "\\level", "\\lp", "\\import", "\\open", "\\using", "\\infixl", "\\bad",
  };
  private static final long TIME_LIMIT_MS = 5000;

  @Test
  public void fuzz() throws Exception {
    long seed = Long.getLong("arend.parser.fuzz.seed", 1);
    int mutants = Integer.getInteger("arend.parser.fuzz.mutants", 20000);
    Path root = ParserGoldenDumpTest.dumpRoot();
    List<ParserDumps.CorpusFile> corpus = new ArrayList<>();
    for (ParserDumps.CorpusFile file : ParserDumps.corpus(Paths.get("").toAbsolutePath(), ParserGoldenDumpTest.snippetDir())) {
      // Small files keep the mutants fast; arend-lib modules are sampled through their snippets and the shorter files.
      if (file.text().length() <= 4000) corpus.add(file);
    }

    Random random = new Random(seed);
    List<String> failures = new ArrayList<>();
    int errors = 0;
    ExecutorService executor = newExecutor();
    try {
      for (int i = 0; i < mutants; i++) {
        ParserDumps.CorpusFile file = corpus.get(random.nextInt(corpus.size()));
        String text = mutate(file.text(), random);
        Future<String> future = executor.submit(() -> ParserDumps.dump(file, text));
        String dump;
        try {
          dump = future.get(TIME_LIMIT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
          failures.add(describe(file, text, "did not terminate in " + TIME_LIMIT_MS + " ms"));
          // The parser thread is stuck; abandon it.
          executor.shutdownNow();
          executor = newExecutor();
          continue;
        } catch (ExecutionException e) {
          failures.add(describe(file, text, "threw " + e.getCause()));
          continue;
        }
        if (dump.startsWith("exception: ")) {
          failures.add(describe(file, text, dump.substring(0, dump.indexOf('\n'))));
          continue;
        }
        if (!hasNoErrors(dump)) errors++;
      }
    } finally {
      executor.shutdownNow();
    }

    Path report = root.resolve("fuzz-failures.txt");
    ParserDumps.write(report, String.join("\n", failures));
    System.out.println("[parser-fuzz] seed " + seed + ": " + mutants + " mutants, " + errors + " with syntax errors, " + failures.size() + " failures; see " + report);
    assertTrue(failures.size() + " failures, see " + report, failures.isEmpty());
  }

  private static ExecutorService newExecutor() {
    return Executors.newSingleThreadExecutor(r -> {
      Thread thread = new Thread(null, r, "parser-fuzz", 64L << 20);
      thread.setDaemon(true);
      return thread;
    });
  }

  private static boolean hasNoErrors(String dump) {
    return dump.startsWith("errors: 0\n") || dump.contains("\nerrors: 0\n");
  }

  /** Applies one to three token deletions, duplications or insertions. */
  private static String mutate(String text, Random random) {
    for (int n = 1 + random.nextInt(3); n > 0; n--) {
      ArendTokenizer.Tokens tokens = ArendTokenizer.tokenize(text, null);
      int count = 0;
      while (tokens.kind(count) != TokenKind.EOF) count++;
      if (count == 0) return text + " " + INSERTED[random.nextInt(INSERTED.length)];
      int i = random.nextInt(count);
      int start = tokens.start(i), end = tokens.end(i);
      text = switch (random.nextInt(3)) {
        case 0 -> text.substring(0, start) + text.substring(end);
        case 1 -> text.substring(0, end) + " " + text.substring(start, end) + text.substring(end);
        default -> text.substring(0, start) + INSERTED[random.nextInt(INSERTED.length)] + " " + text.substring(start);
      };
    }
    return text;
  }

  private static String describe(ParserDumps.CorpusFile file, String text, String problem) {
    return "=== " + file.name() + ": " + problem + "\n" + text + "\n";
  }
}
