package org.arend.core.context.binding;

import org.arend.core.expr.Expression;
import org.arend.core.expr.InferenceReferenceExpression;
import org.arend.core.expr.ReferenceExpression;
import org.arend.core.expr.SubstExpression;
import org.arend.core.expr.visitor.FindBindingVisitor;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Stores free variables of the expression of an {@link EvaluatingBinding}.
 * A substitution looks for free variables in this expression at every reference to the binding, which is slow if the expression is large and there are many references.
 */
public class FreeVariablesCache {
  private record Entry(Expression expression, Set<Binding> variables) {}

  private volatile Entry myEntry;

  /**
   * @return free variables of {@code expression}, or null if it has unsolved inference variables, since its free variables are not known yet.
   */
  public @Nullable Set<Binding> getFreeVariables(Expression expression) {
    Entry entry = myEntry;
    if (entry == null || entry.expression != expression) {
      Collector collector = new Collector();
      if (expression.accept(collector, null)) {
        return null;
      }
      entry = new Entry(expression, collector.myVariables);
      myEntry = entry;
    }
    return entry.variables;
  }

  /**
   * Finds the same variables as {@link FindBindingVisitor}, but collects all of them. Stops at unsolved inference variables.
   */
  private static class Collector extends FindBindingVisitor {
    private final Set<Binding> myVariables = new HashSet<>();

    Collector() {
      super(Collections.emptySet());
    }

    @Override
    public Boolean visitReference(ReferenceExpression expr, Void params) {
      if (!isBound(expr.getBinding())) {
        myVariables.add(expr.getBinding());
      }
      return false;
    }

    @Override
    public Boolean visitInferenceReference(InferenceReferenceExpression expr, Void params) {
      return expr.getSubstExpression() == null || expr.getSubstExpression().accept(this, null);
    }

    @Override
    public Boolean visitSubst(SubstExpression expr, Void params) {
      return expr.isInferenceVariable() || super.visitSubst(expr, params);
    }
  }
}
