package org.arend.typechecking.doubleChecker;

import org.arend.ext.error.ErrorReporter;
import org.arend.ext.error.GeneralError;
import org.arend.ext.error.ListErrorReporter;
import org.arend.naming.reference.TCDefReferable;
import org.arend.server.ProgressReporter;
import org.arend.util.ComputationInterruptedException;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Double-checks definitions in several threads.
 *
 * <p>The double-checker does not modify definitions, so they can be checked independently.
 * Every definition is checked by its own {@link CoreModuleChecker}, which does not share anything with other threads.
 * Errors are reported only by the thread that waits for the results, in the order in which definitions were submitted.
 */
public class ParallelCoreChecker implements AutoCloseable {
  // Terms may be deep, and the default size of the stack of a new thread is usually smaller than that of the main one
  private static final long STACK_SIZE = 64L * 1024 * 1024;

  private final ExecutorService myExecutor;
  private final ProgressReporter<TCDefReferable> myProgressReporter;

  /**
   * @param progressReporter  is invoked from several threads, so it must be thread-safe.
   */
  public ParallelCoreChecker(int numberOfThreads, @NotNull ProgressReporter<TCDefReferable> progressReporter) {
    myProgressReporter = progressReporter;
    AtomicInteger counter = new AtomicInteger();
    myExecutor = Executors.newFixedThreadPool(numberOfThreads, runnable -> {
      Thread thread = new Thread(null, runnable, "arend-double-checker-" + counter.incrementAndGet(), STACK_SIZE);
      thread.setDaemon(true);
      return thread;
    });
  }

  public static int getDefaultNumberOfThreads() {
    return Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
  }

  private record Result(boolean ok, List<GeneralError> errors) {}

  /** Definitions submitted together. */
  public static class Batch {
    private final List<Future<Result>> myResults;

    private Batch(List<Future<Result>> results) {
      myResults = results;
    }

    /**
     * Waits for all definitions to be checked and reports errors in the current thread.
     *
     * @return true if there are no errors.
     */
    public boolean await(ErrorReporter errorReporter) {
      boolean ok = true;
      for (Future<Result> future : myResults) {
        Result result;
        try {
          result = future.get();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new ComputationInterruptedException();
        } catch (ExecutionException e) {
          switch (e.getCause()) {
            case RuntimeException exception -> throw exception;
            case Error error -> throw error;
            default -> throw new IllegalStateException(e.getCause());
          }
        }
        result.errors.forEach(errorReporter::report);
        if (!result.ok) {
          ok = false;
        }
      }
      return ok;
    }
  }

  /** Starts checking definitions without waiting for the results. */
  public Batch submit(List<? extends TCDefReferable> definitions) {
    List<Future<Result>> results = new ArrayList<>(definitions.size());
    for (TCDefReferable definition : definitions) {
      results.add(myExecutor.submit(() -> {
        List<GeneralError> errors = new ArrayList<>();
        boolean ok = new CoreModuleChecker(new ListErrorReporter(errors), myProgressReporter).checkDefinition(definition);
        return new Result(ok, errors);
      }));
    }
    return new Batch(results);
  }

  /** Stops checking. Definitions that are not checked yet are skipped. */
  @Override
  public void close() {
    myExecutor.shutdownNow();
  }
}
