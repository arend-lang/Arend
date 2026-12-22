package org.arend.frontend;

import org.arend.typechecking.doubleChecker.ParallelCoreChecker;
import org.junit.Test;

import static org.junit.Assert.*;

/** Parsing of {@code --double-check-threads} and {@code --typecheck-threads}. */
public class DoubleCheckThreadsTest {
  private static int threads(String... args) {
    ConsoleMain.ParsedArgs parsed = ConsoleMain.parseArgs(args);
    assertNotNull("arguments should have parsed: " + String.join(" ", args), parsed.cmdLine());
    return ConsoleMain.getDoubleCheckThreads(parsed.cmdLine());
  }

  private static void assertRejected(String... args) {
    ConsoleMain.ParsedArgs parsed = ConsoleMain.parseArgs(args);
    assertNull("arguments should have been rejected: " + String.join(" ", args), parsed.cmdLine());
    assertTrue(parsed.failed());
  }

  @Test
  public void theDefaultIsUsedWithoutTheOption() {
    assertEquals(ParallelCoreChecker.getDefaultNumberOfThreads(), threads("-c", "lib"));
    assertEquals(ParallelCoreChecker.getDefaultNumberOfThreads(), threads("--double-check", "lib"));
  }

  @Test
  public void anExplicitValueIsUsed() {
    assertEquals(3, threads("-c", "--double-check-threads", "3", "lib"));
    assertEquals(1, threads("--double-check", "--double-check-threads=1", "lib"));
  }

  @Test
  public void aBadValueIsRejected() {
    for (String value : new String[] { "0", "-1", "abc" }) {
      assertRejected("-c", "--double-check-threads", value);
      assertRejected("-c", "--double-check-threads=" + value);
    }
    assertRejected("-c", "--double-check-threads");
  }

  @Test
  public void typecheckThreads() {
    ConsoleMain.ParsedArgs parsed = ConsoleMain.parseArgs(new String[] { "--typecheck-threads", "3", "lib" });
    assertEquals(3, ConsoleMain.getTypecheckThreads(parsed.cmdLine()));
    assertEquals(ParallelCoreChecker.getDefaultNumberOfThreads(), ConsoleMain.getDoubleCheckThreads(parsed.cmdLine()));
    assertRejected("--typecheck-threads", "0", "lib");
    assertRejected("--typecheck-threads", "abc", "lib");
  }
}
