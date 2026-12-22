package org.arend.server;

import org.arend.error.DummyErrorReporter;
import org.arend.ext.error.ErrorReporter;
import org.arend.ext.module.ModuleLocation;
import org.arend.naming.reference.TCDefReferable;
import org.arend.term.concrete.Concrete;
import org.arend.typechecking.computation.CancellationIndicator;
import org.arend.ext.module.FullName;
import org.arend.typechecking.visitor.ArendCheckerFactory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * Stores a set of modules that can be resolved and typechecked.
 */
public interface ArendChecker {
  /**
   * Resolves stored modules.
   */
  void resolveModules(@NotNull CancellationIndicator indicator, @NotNull ProgressReporter<ModuleLocation> progressReporter);

  /**
   * Resolves stored modules together with their dependencies if they are not already resolved.
   */
  void resolveAll(@NotNull CancellationIndicator indicator, @NotNull ProgressReporter<ModuleLocation> progressReporter);

  /**
   * Typechecks given definitions.
   *
   * @param definitions     definitions to be typechecked; if {@code null}, typechecks all definitions in stored modules.
   * @param errorReporter   reports not found definitions.
   * @return the number of definitions that were typechecked, including those that were checked by another computation while this one was waiting for them.
   */
  int typecheck(@Nullable List<FullName> definitions, @NotNull ErrorReporter errorReporter, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter);

  /**
   * The same as {@link #typecheck(List, ErrorReporter, CancellationIndicator, ProgressReporter)}, but uses several threads.
   * Definitions are scheduled according to their dependencies, and errors are reported in the same order as with a single thread.
   * The core terms of a few definitions may slightly vary between runs, since some algorithms iterate over identity-based hash collections.
   * This also happens with a single thread, but identity hash codes vary much more if there are several of them.
   * If the number of threads is 1, the definitions are checked in the current thread.
   * If the computation is cancelled, the definitions that are already checked are kept.
   * Several computations can run simultaneously, even if they need the same definitions: each of them is checked only once.
   *
   * @param progressReporter  is invoked from several threads if {@code numberOfThreads} is greater than 1, so it must be thread-safe.
   *                          It receives the errors of definitions as soon as they are checked, that is in an arbitrary order.
   */
  default int typecheck(@Nullable List<FullName> definitions, @NotNull ErrorReporter errorReporter, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter, int numberOfThreads) {
    return typecheck(definitions, errorReporter, indicator, progressReporter);
  }

  default int typecheck(@NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter) {
    return typecheck(null, DummyErrorReporter.INSTANCE, indicator, progressReporter);
  }

  /**
   * Typechecks the given definition with a custom checker.
   *
   * @param definition      the definition to be typechecked.
   * @param checkerFactory  a factory for creating Arend checkers.
   *                        If it is {@code null}, the default factory will be used.
   *                        If it is not {@code null}, then the definitions will be re-checked even if they were already checked.
   *                        Additionally, in this case, the state of the server won't be changed.
   *                        Note that dependencies of the definitions are always checked with the default factory.
   * @param renamed         If not {@code null}, will be populated with renamed referables.
   * @param errorReporter   reports not found definitions.
   * @return the number of definitions that were typechecked.
   */
  int typecheck(@NotNull FullName definition, @NotNull ArendCheckerFactory checkerFactory, @Nullable Map<TCDefReferable, TCDefReferable> renamed, @NotNull ErrorReporter errorReporter, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter);

  ArendChecker EMPTY = new ArendChecker() {
    @Override
    public void resolveModules(@NotNull CancellationIndicator indicator, @NotNull ProgressReporter<ModuleLocation> progressReporter) {}

    @Override
    public void resolveAll(@NotNull CancellationIndicator indicator, @NotNull ProgressReporter<ModuleLocation> progressReporter) {}

    @Override
    public int typecheck(@Nullable List<FullName> definitions, @NotNull ErrorReporter errorReporter, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter) {
      return 0;
    }

    @Override
    public int typecheck(@NotNull FullName definition, @NotNull ArendCheckerFactory checkerFactory, @Nullable Map<TCDefReferable, TCDefReferable> renamed, @NotNull ErrorReporter errorReporter, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter) {
      return 0;
    }
  };
}
