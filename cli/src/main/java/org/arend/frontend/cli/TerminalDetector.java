package org.arend.frontend.cli;

import java.io.IOException;

/** Tells whether stderr, where the progress line is printed, is a terminal, where it can be erased, and not a file or a pipe. */
public final class TerminalDetector {
  private TerminalDetector() {}

  /**
   * Java can only tell whether both stdin and stdout are terminals, see {@link System#console()}.
   * That is a wrong answer for {@code arend | tee log}, where the progress line still goes to the terminal,
   * so we ask {@code test}, which inherits our stderr. {@code System.console()} is used where there is no such program.
   */
  public static boolean isErrTerminal() {
    try {
      Process process = new ProcessBuilder("test", "-t", "2").redirectError(ProcessBuilder.Redirect.INHERIT).start();
      return process.waitFor() == 0;
    } catch (IOException e) {
      return System.console() != null;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }
}
