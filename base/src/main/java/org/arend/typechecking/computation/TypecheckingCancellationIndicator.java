package org.arend.typechecking.computation;

import org.arend.naming.reference.TCDefReferable;
import org.arend.term.concrete.Concrete;
import org.arend.typechecking.order.listener.CollectingOrderingListener;

import java.util.List;
import java.util.Set;

public class TypecheckingCancellationIndicator extends BooleanCancellationIndicator {
  private final CancellationIndicator myIndicator;
  private List<CollectingOrderingListener.Element> myElements;
  private volatile boolean myInvalidated;

  public TypecheckingCancellationIndicator(CancellationIndicator indicator) {
    myIndicator = indicator;
  }

  public void setElements(List<CollectingOrderingListener.Element> elements) {
    myElements = elements;
  }

  /**
   * @return true if the computation was cancelled because some of the definitions were changed, so the results cannot be used.
   */
  public boolean isInvalidated() {
    return myInvalidated;
  }

  @Override
  public boolean isCanceled() {
    return super.isCanceled() || myIndicator.isCanceled();
  }

  @Override
  public void cancel() {
    super.cancel();
    myIndicator.cancel();
  }

  @Override
  public void cancel(Set<? extends TCDefReferable> definitions) {
    if (myElements == null) return;
    for (CollectingOrderingListener.Element element : myElements) {
      for (Concrete.ResolvableDefinition definition : element.getAllDefinitions()) {
        if (definitions.contains(definition.getData())) {
          myInvalidated = true;
          cancel();
          return;
        }
      }
    }
  }
}
