package org.arend.server;

import org.arend.ext.error.GeneralError;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public interface ProgressReporter<T> {
  void beginProcessing(int numberOfItems);

  /** Invoked instead of {@link #beginProcessing(int)} if the items are known in advance. */
  default void beginProcessing(@NotNull List<? extends T> items) {
    beginProcessing(items.size());
  }

  void beginItem(@NotNull T item);

  void endItem(@NotNull T item);

  /** Invoked instead of {@link #endItem(Object)} if the errors that were found while the item was processed are known. */
  default void endItem(@NotNull T item, @NotNull List<GeneralError> errors) {
    endItem(item);
  }

  ProgressReporter<?> EMPTY = new ProgressReporter<>() {
    @Override
    public void beginProcessing(int numberOfItems) {}

    @Override
    public void beginItem(@NotNull Object item) {}

    @Override
    public void endItem(@NotNull Object item) {}
  };

  static <T> ProgressReporter<T> empty() {
    //noinspection unchecked
    return (ProgressReporter<T>) EMPTY;
  }
}
