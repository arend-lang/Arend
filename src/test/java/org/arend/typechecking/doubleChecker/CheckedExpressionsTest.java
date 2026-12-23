package org.arend.typechecking.doubleChecker;

import org.arend.core.context.binding.Binding;
import org.arend.core.context.param.TypedSingleDependentLink;
import org.arend.core.definition.FunctionDefinition;
import org.arend.core.expr.Expression;
import org.arend.core.expr.FunCallExpression;
import org.arend.core.expr.LamExpression;
import org.arend.core.expr.ReferenceExpression;
import org.arend.core.expr.SmallIntegerExpression;
import org.arend.core.expr.UniverseExpression;
import org.arend.core.subst.Levels;
import org.arend.ext.core.context.BindingVariance;
import org.arend.typechecking.TypeCheckingTestCase;
import org.arend.typechecking.implicitargs.equations.DummyEquations;
import org.junit.Test;

import java.util.HashSet;
import java.util.List;

import static org.arend.core.expr.ExpressionFactory.Nat;
import static org.junit.Assert.*;

/**
 * An expression that was already checked should be checked again if the context does not allow it anymore.
 */
public class CheckedExpressionsTest extends TypeCheckingTestCase {
  private final CoreExpressionChecker myChecker = new CoreExpressionChecker(new HashSet<>(), DummyEquations.getInstance(), null);

  private Expression call(String name, Expression argument) {
    return FunCallExpression.make((FunctionDefinition) getDefinition(name), Levels.EMPTY, List.of(argument));
  }

  private void assertCorrect(Expression expr) {
    assertNotNull(expr.accept(myChecker, null));
  }

  private void assertIncorrect(Expression expr) {
    assertThrows(CoreException.class, () -> expr.accept(myChecker, null));
  }

  @Test
  public void variableIsNotAvailable() {
    typeCheckModule("\\func f (n : Nat) => n");
    Binding x = new TypedSingleDependentLink(true, "x", Nat());
    Expression expr = call("f", new ReferenceExpression(x));
    assertIncorrect(expr);
    myChecker.addBinding(x, null);
    assertCorrect(expr);
    assertCorrect(expr);
    myChecker.removeBinding(x);
    assertIncorrect(expr);
    myChecker.addBinding(x, null);
    assertCorrect(expr);
  }

  @Test
  public void variableIsAlreadyBound() {
    typeCheckModule("\\func f (g : Nat -> Nat) => g 0");
    TypedSingleDependentLink x = new TypedSingleDependentLink(true, "x", Nat());
    Expression expr = call("f", new LamExpression(x, new ReferenceExpression(x)));
    assertCorrect(expr);
    assertCorrect(expr);
    myChecker.addBinding(x, null);
    assertIncorrect(expr);
    myChecker.removeBinding(x);
    assertCorrect(expr);
  }

  @Test
  public void covariantVariableIsHidden() {
    typeCheckModule("""
      \\func f (n :⁺ Nat) => n
      \\func g (n : Nat) => n
      """);
    Binding x = new TypedSingleDependentLink(true, "x", Nat(), false, BindingVariance.COVARIANT);
    Expression expr = call("f", new ReferenceExpression(x));
    myChecker.addBinding(x, null);
    assertCorrect(expr);
    assertIncorrect(call("g", expr));
    assertCorrect(expr);
  }

  @Test
  public void expectedTypeIsChecked() {
    typeCheckModule("\\func f (n : Nat) => n");
    Expression expr = call("f", new SmallIntegerExpression(0));
    assertCorrect(expr);
    assertThrows(CoreException.class, () -> expr.accept(myChecker, UniverseExpression.OMEGA));
  }
}
