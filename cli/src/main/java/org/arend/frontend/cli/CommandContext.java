package org.arend.frontend.cli;

import org.arend.ext.error.ErrorReporter;
import org.arend.ext.error.GeneralError;
import org.arend.ext.module.LongName;
import org.arend.ext.module.ModuleLocation;
import org.arend.ext.module.ModulePath;
import org.arend.ext.prettyprinting.PrettyPrinterFlag;
import org.arend.ext.util.Pair;
import org.arend.frontend.cli.daemon.server.StreamRedirector;
import org.arend.frontend.library.BinaryLoader;
import org.arend.frontend.library.CliServerRequester;
import org.arend.frontend.library.LibraryManager;
import org.arend.frontend.library.SourceLibrary;
import org.arend.naming.reference.LocatedReferable;
import org.arend.naming.scope.EmptyScope;
import org.arend.server.ArendServer;
import org.arend.term.prettyprint.PrettyPrinterConfigWithRenamer;
import org.arend.typechecking.computation.CancellationIndicator;
import org.arend.typechecking.computation.UnstoppableCancellationIndicator;
import org.arend.typechecking.error.local.GoalError;
import org.arend.util.FileUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Per-run state shared across CLI command handlers: what used to be the fields and local
 * variables of {@code ConsoleMain.run()}. {@link CliSetup} populates it before any handler runs.
 *
 * <p>The fields are public on purpose. This is one method's locals given a name, not an
 * abstraction over them, and accessors would only obscure that.
 */
public class CommandContext {
  // ───────── server and library state: populated by CliSetup, then mostly read-only ─────────

  public LibraryManager libraryManager;
  public CliServerRequester requester;

  /** Loads {@code .arc} caches in bulk before a typecheck; see {@code BinaryLoader}. */
  public BinaryLoader binaryLoader;
  public ArendServer server;
  public final List<SourceLibrary> requestedLibraries = new ArrayList<>();
  public final Set<Pair<ModulePath, LongName>> requestedModules = new LinkedHashSet<>();
  /** Module positionals containing {@code *}; expanded into {@link #requestedModules} by {@code CliSetup.expandModulePatterns}. */
  public final List<String> requestedModulePatterns = new ArrayList<>();
  public final List<Path> libDirs = new ArrayList<>();
  public boolean doubleCheck;
  public boolean recompile;

  /** If true, persist typechecked modules as {@code .arc} binary caches after typechecking. */
  public boolean serialize;

  /**
   * The argv the daemon was started with, or null for a local run. The daemon's {@code refresh}
   * op re-dispatches these, with the modules the server already holds appended as targets, so
   * that source-timestamp checks pick up edits in the cones earlier commands loaded.
   */
  public String[] bootstrapArgs;

  /**
   * Trips the long-running commands. A local run leaves the unstoppable default; the daemon
   * worker swaps in a per-task indicator, so a client {@code cancel} reaches
   * {@code ComputationRunner.checkCanceled()} inside the typechecker.
   */
  public CancellationIndicator cancellation = UnstoppableCancellationIndicator.INSTANCE;

  /**
   * Whether stderr of the current command is a terminal, so that the progress line can be erased.
   * The daemon worker sets it for each task to what the client says about itself.
   */
  public boolean terminal;

  // ───────── per-run bookkeeping consulted across phases ─────────

  public boolean exitWithError;
  public final Map<ModuleLocation, GeneralError.Level> moduleResults = new LinkedHashMap<>();

  /** What was printed for each module by {@link #reportAndPrint(ModuleLocation, GeneralError)}. */
  public final Map<ModuleLocation, DiagnosticCounts> moduleCounts = new LinkedHashMap<>();

  /**
   * Whether a diagnostic the server reports is printed as it arrives. The typecheck pipeline
   * turns this off for its own duration: it prints each module's diagnostics from the server's
   * error store instead, right after that module is checked, which is the only account that is
   * also correct on a warm server. Everything else — the REPL above all — leaves it on and gets
   * the stream. Diagnostics reported directly rather than through the server are unaffected;
   * see {@link #reportAndPrint}.
   */
  public boolean streamDiagnostics = true;

  // ───────── progress line ─────────

  private boolean myProgressActive;
  private int myLastProgressLength;

  /**
   * How long the progress line is not redrawn after a diagnostic or a header. In {@code arend | tee log}, such output gets to the
   * terminal through another process, while the progress line gets there directly and would come first.
   */
  private static final long PROGRESS_DELAY_MILLIS = 100;

  // The delayed line is printed by another thread, so everything that prints a progress line, a diagnostic, or a header is synchronized
  private String myDelayedProgress;
  private long myLastOutputTime = System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(PROGRESS_DELAY_MILLIS);

  /**
   * Overwrites the single stderr line that says which module is being typechecked (or
   * double-checked; {@code action} names the phase). A cold run
   * over a library the size of arend-lib is two minutes of silence without it, with no way to
   * tell a slow module from a hang.
   *
   * <p>It is a partial line, so anything else that writes has to call {@link #finishProgressLine}
   * first or land in the middle of it. Both error reporters here do; so must every banner.
   */
  public void reportModuleProgress(String action, int checked, int total, ModulePath modulePath) {
    reportModuleProgress(action, checked, total, modulePath.toString());
  }

  /** Same as {@link #reportModuleProgress(String, int, int, ModulePath)}, for an arbitrary target such as {@code Module:def}. */
  public void reportModuleProgress(String action, int checked, int total, String target) {
    reportProgress(checked + 1, total, action + " " + target);
  }

  /** Overwrites the progress line with an arbitrary text after the counter; see {@link #reportModuleProgress(String, int, int, ModulePath)}. */
  public synchronized void reportProgress(int count, int total, String text) {
    String line = "[" + count + "/" + total + "] " + text;
    long delay = terminal ? TimeUnit.MILLISECONDS.toNanos(PROGRESS_DELAY_MILLIS) - (System.nanoTime() - myLastOutputTime) : 0;
    if (delay <= 0) {
      myDelayedProgress = null;
      printProgress(line);
      return;
    }

    myDelayedProgress = line;
    Consumer<Runnable> output = StreamRedirector.bindCurrentThread();
    CompletableFuture.delayedExecutor(delay, TimeUnit.NANOSECONDS).execute(() -> {
      synchronized (this) {
        // Compared by identity: it is null or another line if something was printed in the meantime
        if (myDelayedProgress != line) return;
        myDelayedProgress = null;
        output.accept(() -> printProgress(line));
      }
    });
  }

  private void printProgress(String line) {
    StringBuilder sb = new StringBuilder().append('\r').append(line);
    int pad = myLastProgressLength - line.length();
    if (pad > 0) {
      sb.repeat(" ", pad);
    }
    System.err.print(sb);
    System.err.flush();
    myLastProgressLength = line.length();
    myProgressActive = true;
  }

  /**
   * Removes the progress line if one is open, so the next write starts on a fresh line.
   *
   * <p>It is erased on a terminal. Nothing can be erased in a file or a pipe, so there it is terminated instead:
   * otherwise, the next write would be a continuation of it.
   */
  public synchronized void finishProgressLine() {
    myDelayedProgress = null;
    if (myProgressActive) {
      if (terminal) {
        System.err.print("\r" + " ".repeat(myLastProgressLength) + "\r");
        System.err.flush();
      } else {
        System.err.println();
      }
      myProgressActive = false;
      myLastProgressLength = 0;
    }
  }

  /** Prints the header of a phase; the progress line is delayed after it in the same way as after a diagnostic. */
  public synchronized void printHeader(String title) {
    finishProgressLine();
    System.out.println();
    System.out.println("--- " + title + " ---");
    System.out.flush();
    myLastOutputTime = System.nanoTime();
  }

  // ───────── reporters ─────────

  /**
   * Plain stderr reporter; flips {@link #exitWithError} on an ERROR, like {@link #dispatchError}.
   *
   * <p>Only on an ERROR: it also carries recoverable warnings — an unreadable binary cache, say,
   * a condition the very same run then repairs — and failing on those exits 1 for a run in which
   * nothing was wrong. Callers that must fail on a lower level set the flag themselves.
   */
  public final ErrorReporter systemErrErrorReporter = error -> {
    synchronized (this) {
      finishProgressLine();
      System.err.println(error);
      System.err.flush();
      myLastOutputTime = System.nanoTime();
    }
    if (error.level == GeneralError.Level.ERROR) exitWithError = true;
  };

  /**
   * The reporter registered on the server: records each module's worst diagnostic level, and
   * prints as the diagnostic arrives unless {@link #streamDiagnostics} is off. The level is
   * recorded either way — it is a floor under the verdict, never the whole of it.
   */
  public final ErrorReporter errorReporter = error -> {
    recordLevels(error);
    if (streamDiagnostics) dispatchError(error);
  };

  /**
   * Discards everything that belongs to the command just finished, so this context can serve
   * another one. Anything left behind is a diagnostic, an exit code or a target from the
   * previous command leaking into the next.
   *
   * <p>The reset lives here rather than at the call site: a field added to this class and
   * forgotten in a reset method somewhere else is a leak nobody would find.
   */
  public synchronized void beginCommand() {
    exitWithError = false;
    moduleResults.clear();
    moduleCounts.clear();
    streamDiagnostics = true;
    requestedModules.clear();
    requestedModulePatterns.clear();
    // A command that ended without finishProgressLine() -- cancelled, or unwound by a throw --
    // leaves a partial line open. Carried into the next command it costs a blank line before its
    // first diagnostic, and a padding width measured against somebody else's module name.
    myProgressActive = false;
    myLastProgressLength = 0;
    myDelayedProgress = null;
  }

  public void updateSourceResult(ModuleLocation module, GeneralError.Level result) {
    if (module == null) return;
    GeneralError.Level prevResult = moduleResults.get(module);
    if (prevResult == null || result.ordinal() > prevResult.ordinal()) {
      moduleResults.put(module, result);
    }
  }

  /**
   * Records {@code error} against its module and prints it, whatever {@link #streamDiagnostics}
   * says. This is the entry point for diagnostics that never reach the server's error store and
   * so cannot be read back from it: the double-checker's, and the pipeline's own replay of what
   * the store does hold.
   */
  public void reportAndPrint(GeneralError error) {
    recordLevels(error);
    dispatchError(error);
  }

  /**
   * Same as {@link #reportAndPrint(GeneralError)}, and also counts {@code error} for {@code module}.
   *
   * <p>The module is a parameter since it cannot be computed from the error: an error affecting
   * several definitions is split into one error for each of them, but every part still names all
   * of the definitions.
   */
  public void reportAndPrint(ModuleLocation module, GeneralError error) {
    moduleCounts.computeIfAbsent(module, k -> new DiagnosticCounts()).add(error.level);
    reportAndPrint(error);
  }

  private void recordLevels(GeneralError error) {
    error.forAffectedDefinitions((referable, err) -> {
      if (referable instanceof LocatedReferable located) {
        updateSourceResult(located.getLocation(), err.level);
      }
    });
  }

  /** Render one diagnostic to stdout/stderr, goal-aware. */
  private void dispatchError(GeneralError error) {
    if (error.level == GeneralError.Level.ERROR) exitWithError = true;
    PrettyPrinterConfigWithRenamer ppConfig = new PrettyPrinterConfigWithRenamer(EmptyScope.INSTANCE);
    if (error instanceof GoalError) {
      ppConfig.expressionFlags = EnumSet.of(PrettyPrinterFlag.SHOW_LOCAL_FIELD_INSTANCE);
    }
    String errorText = error.getDoc(ppConfig).toString();
    synchronized (this) {
      finishProgressLine();
      if (error.isSevere()) {
        System.err.println(errorText);
        System.err.flush();
      } else {
        System.out.println(errorText);
        System.out.flush();
      }
      myLastOutputTime = System.nanoTime();
    }
  }

  /** Parse a "{@code Module.Path[:Def.Long.Name]}" string. Reports illegality via {@link #systemErrErrorReporter}. */
  public Pair<ModulePath, LongName> parseFullName(String fullName) {
    ModulePath modulePath;
    LongName longName = null;
    int index = fullName.indexOf(':');
    if (index >= 0) {
      longName = LongName.fromString(fullName.substring(index + 1));
      if (!FileUtils.isCorrectDefinitionName(longName)) {
        systemErrErrorReporter.report(FileUtils.illegalDefinitionName(longName.toString()));
        return null;
      }
      fullName = fullName.substring(0, index);
    }
    modulePath = ModulePath.fromString(fullName);
    if (!FileUtils.isCorrectModulePath(modulePath)) {
      systemErrErrorReporter.report(FileUtils.illegalModuleName(modulePath.toString()));
      return null;
    }
    return new Pair<>(modulePath, longName);
  }
}
