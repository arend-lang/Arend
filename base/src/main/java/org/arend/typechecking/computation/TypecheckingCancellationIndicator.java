package org.arend.typechecking.computation;

import org.arend.naming.reference.TCDefReferable;

import java.util.Set;

/**
 * Cancels a typechecking job together with the computation that started it.
 */
public class TypecheckingCancellationIndicator implements CancellationIndicator {
  private final CancellationIndicator myIndicator;
  private volatile boolean myCanceled;
  private volatile Set<? extends TCDefReferable> myDefinitions = Set.of();

  public TypecheckingCancellationIndicator(CancellationIndicator indicator) {
    myIndicator = indicator;
  }

  /** Sets the definitions the job is working on. */
  public void setDefinitions(Set<? extends TCDefReferable> definitions) {
    myDefinitions = definitions;
  }

  @Override
  public boolean isCanceled() {
    return myCanceled || myIndicator.isCanceled();
  }

  @Override
  public void cancel() {
    myCanceled = true;
    myIndicator.cancel();
  }

  @Override
  public void cancel(Set<? extends TCDefReferable> definitions) {
    Set<? extends TCDefReferable> own = myDefinitions;
    Set<? extends TCDefReferable> smaller = own.size() < definitions.size() ? own : definitions;
    Set<? extends TCDefReferable> larger = smaller == own ? definitions : own;
    for (TCDefReferable definition : smaller) {
      if (larger.contains(definition)) {
        cancel();
        return;
      }
    }
  }
}
