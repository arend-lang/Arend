package org.arend.typechecking.doubleChecker;

import org.arend.core.context.binding.Binding;
import org.arend.ext.core.context.BindingVariance;

import java.util.*;

/**
 * The set of bindings available at the current point of double-checking.
 *
 * <p>Checking an invariant argument hides the bindings that are not invariant, which happens for most arguments,
 * while such bindings are rare. So the context is never copied: hiding removes only these bindings,
 * and the changes made while they are hidden are recorded and undone afterwards.
 */
class CheckerContext {
  private final Set<Binding> myBindings;

  /**
   * The bindings of the context that were not invariant when they were added.
   * The variance of a parameter may be temporarily changed to invariant, so it must be checked again.
   */
  private final Set<Binding> myVariantBindings = new HashSet<>();

  private record Change(Binding binding, boolean isAdded) {}

  private final List<Change> myChanges = new ArrayList<>();
  private int myHiddenScopes = 0;

  CheckerContext(Set<Binding> bindings) {
    myBindings = bindings;
    for (Binding binding : bindings) {
      if (binding.getVariance() != BindingVariance.INVARIANT) {
        myVariantBindings.add(binding);
      }
    }
  }

  boolean contains(Binding binding) {
    return myBindings.contains(binding);
  }

  /** @return false if the binding is already in the context. */
  boolean add(Binding binding) {
    if (!myBindings.add(binding)) return false;
    if (binding.getVariance() != BindingVariance.INVARIANT) {
      myVariantBindings.add(binding);
    }
    if (myHiddenScopes > 0) {
      myChanges.add(new Change(binding, true));
    }
    return true;
  }

  void remove(Binding binding) {
    if (!myBindings.remove(binding)) return;
    myVariantBindings.remove(binding);
    if (myHiddenScopes > 0) {
      myChanges.add(new Change(binding, false));
    }
  }

  void clear() {
    myBindings.clear();
    myVariantBindings.clear();
    myChanges.clear();
    myHiddenScopes = 0;
  }

  /** Hides the bindings that are not invariant until the result is closed, which restores the context completely. */
  HiddenScope hideVariantBindings() {
    HiddenScope scope = new HiddenScope(myChanges.size());
    myHiddenScopes++;
    if (!myVariantBindings.isEmpty()) {
      for (Binding binding : new ArrayList<>(myVariantBindings)) {
        if (binding.getVariance() != BindingVariance.INVARIANT) {
          remove(binding);
        }
      }
    }
    return scope;
  }

  class HiddenScope implements AutoCloseable {
    private final int mySize;

    private HiddenScope(int size) {
      mySize = size;
    }

    @Override
    public void close() {
      myHiddenScopes--;
      while (myChanges.size() > mySize) {
        Change change = myChanges.removeLast();
        if (change.isAdded) {
          myBindings.remove(change.binding);
          myVariantBindings.remove(change.binding);
        } else {
          myBindings.add(change.binding);
          // Its variance may have been changed since it was added, so it is always recorded
          myVariantBindings.add(change.binding);
        }
      }
    }
  }
}
