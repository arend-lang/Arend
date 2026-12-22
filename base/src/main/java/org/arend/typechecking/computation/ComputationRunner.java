package org.arend.typechecking.computation;

import org.arend.util.ComputationInterruptedException;

import java.util.function.Supplier;

/**
 * Runs computations that can be cancelled.
 * The cancellation indicator belongs to the current thread, so different computations can run simultaneously.
 * If a computation uses other threads, they must be run with its indicator.
 */
public class ComputationRunner<T> {
  private static final ThreadLocal<CancellationIndicator> CANCELLATION_INDICATOR = ThreadLocal.withInitial(() -> UnstoppableCancellationIndicator.INSTANCE);

  public static void checkCanceled() throws ComputationInterruptedException {
    CANCELLATION_INDICATOR.get().checkCanceled();
  }

  public static CancellationIndicator getCancellationIndicator() {
    return CANCELLATION_INDICATOR.get();
  }

  protected T computationInterrupted() {
    return null;
  }

  /**
   * Invokes the function with the specified indicator in the current thread and restores the previous one afterwards.
   *
   * @param cancellationIndicator   if it is {@code null}, the current indicator is used.
   */
  public static <T> T withIndicator(CancellationIndicator cancellationIndicator, Supplier<T> supplier) {
    if (cancellationIndicator == null) return supplier.get();
    CancellationIndicator previous = CANCELLATION_INDICATOR.get();
    CANCELLATION_INDICATOR.set(cancellationIndicator);
    try {
      return supplier.get();
    } finally {
      CANCELLATION_INDICATOR.set(previous);
    }
  }

  public T run(CancellationIndicator cancellationIndicator, Supplier<T> runnable) {
    try {
      return withIndicator(cancellationIndicator, runnable);
    } catch (ComputationInterruptedException ignored) {
      return computationInterrupted();
    }
  }
}
