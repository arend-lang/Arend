package org.arend.typechecking.doubleChecker;

import org.arend.core.context.param.EmptyDependentLink;
import org.arend.core.context.param.TypedDependentLink;
import org.arend.core.expr.ExpressionFactory;
import org.arend.ext.core.context.BindingVariance;
import org.junit.Test;

import java.util.HashSet;

import static org.junit.Assert.*;

public class CheckerContextTest {
  private final CheckerContext myContext = new CheckerContext(new HashSet<>());

  private static TypedDependentLink param(String name, BindingVariance variance) {
    return new TypedDependentLink(true, name, ExpressionFactory.Nat(), false, variance, EmptyDependentLink.getInstance());
  }

  @Test
  public void hidesOnlyVariantBindings() {
    var x = param("x", BindingVariance.INVARIANT);
    var y = param("y", BindingVariance.COVARIANT);
    myContext.add(x);
    myContext.add(y);
    try (var ignored = myContext.hideVariantBindings()) {
      assertTrue(myContext.contains(x));
      assertFalse(myContext.contains(y));
    }
    assertTrue(myContext.contains(x));
    assertTrue(myContext.contains(y));
    assertFalse(myContext.add(y));
  }

  @Test
  public void restoresChangesMadeInNestedScopes() {
    var x = param("x", BindingVariance.INVARIANT);
    var y = param("y", BindingVariance.COVARIANT);
    var z = param("z", BindingVariance.COVARIANT);
    var w = param("w", BindingVariance.INVARIANT);
    myContext.add(x);
    myContext.add(y);
    try (var ignored = myContext.hideVariantBindings()) {
      assertTrue(myContext.add(z));
      try (var ignored2 = myContext.hideVariantBindings()) {
        assertFalse(myContext.contains(z));
        assertTrue(myContext.add(w));
        myContext.remove(x);
      }
      assertTrue(myContext.contains(x));
      assertTrue(myContext.contains(z));
      assertFalse(myContext.contains(w));
      assertFalse(myContext.contains(y));
    }
    assertTrue(myContext.contains(x));
    assertTrue(myContext.contains(y));
    assertFalse(myContext.contains(z));
  }

  @Test
  public void respectsTemporarilyChangedVariance() {
    var x = param("x", BindingVariance.COVARIANT);
    myContext.add(x);
    x.setVariance(BindingVariance.INVARIANT);
    try (var ignored = myContext.hideVariantBindings()) {
      assertTrue(myContext.contains(x));
    }
    x.setVariance(BindingVariance.COVARIANT);
    try (var ignored = myContext.hideVariantBindings()) {
      assertFalse(myContext.contains(x));
    }
    assertTrue(myContext.contains(x));
  }
}
