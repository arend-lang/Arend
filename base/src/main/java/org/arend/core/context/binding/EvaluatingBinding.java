package org.arend.core.context.binding;

import org.arend.core.expr.Expression;
import org.arend.ext.core.context.CoreEvaluatingBinding;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Set;

public interface EvaluatingBinding extends Binding, CoreEvaluatingBinding {
  @NotNull @Override Expression getExpression();

  /**
   * @return free variables of the expression, or null if they are not known.
   */
  default @Nullable Set<Binding> getFreeVariables() {
    return null;
  }
}
