package org.arend.core.expr.let;

import org.arend.core.context.binding.Binding;
import org.arend.core.context.binding.EvaluatingBinding;
import org.arend.core.context.binding.FreeVariablesCache;
import org.arend.core.expr.Expression;
import org.arend.ext.core.context.BindingVariance;
import org.jetbrains.annotations.Nullable;

import java.util.Set;

public class LetClause extends HaveClause implements EvaluatingBinding {
  private final FreeVariablesCache myFreeVariables = new FreeVariablesCache();

  protected LetClause(String name, LetClausePattern pattern, Expression expression, BindingVariance variance) {
    super(name, pattern, expression, variance);
  }

  @Override
  public @Nullable Set<Binding> getFreeVariables() {
    return myFreeVariables.getFreeVariables(getExpression());
  }

  public static HaveClause make(boolean isLet, String name, LetClausePattern pattern, Expression expression, BindingVariance variance) {
    return isLet ? new LetClause(name, pattern, expression, variance) : new HaveClause(name, pattern, expression, variance);
  }
}
