package org.arend.typechecking;

import org.arend.core.definition.FunctionDefinition;
import org.arend.core.expr.DataCallExpression;
import org.arend.core.expr.Expression;
import org.arend.core.expr.visitor.StripVisitor;
import org.arend.core.subst.InPlaceLevelSubstVisitor;
import org.arend.core.subst.SimpleLevelSubstitution;
import org.arend.core.sort.Level;
import org.arend.core.context.binding.ParamLevelVariable;
import org.junit.Test;

import java.math.BigInteger;
import java.util.Iterator;

import static org.junit.Assert.*;

/**
 * Expressions are shared between definitions, which can be checked in different threads, so finished expressions must never be modified.
 */
public class StripVisitorTest extends TypeCheckingTestCase {
  private static void assertUnchanged(Expression expr) {
    assertSame(expr, expr.accept(new StripVisitor(), null));
  }

  @Test
  public void finishedExpressionsAreNotCopied() {
    typeCheckModule("""
      \\record R (A : \\Type) (a : A)
      \\data D (A : \\Type) (n : Nat) | con A (D A n)
      \\func f (A : \\Type) (g : A -> \\Sigma A Nat) (x : D A 5) (r : R A) (p : 1 = 1) : \\Sigma (D A 5) (R A) (\\Pi (n : Nat) -> n = n) (\\Set0 -> \\Prop)
        => (con (g r.a).1 x, \\new R A { | a => (g r.a).1 }, \\lam n => path (\\lam i => idp {_} {n} @ i), \\lam X => 0 = 0)
      \\func h (n : Nat) : Nat => \\let | m => suc n | k : Nat => m Nat.+ n \\in \\case k \\with { | 0 => m | suc l => l }
      \\func arr => 1 :: 2 :: nil
      """);
    for (String name : new String[] { "f", "h", "arr" }) {
      FunctionDefinition def = (FunctionDefinition) getDefinition(name);
      assertUnchanged(def.getResultType());
      assertUnchanged((Expression) def.getBody());
    }
  }

  @Test
  public void finishedExpressionsAreNotModified() {
    typeCheckModule("""
      \\data D (A : \\Type) (n : Nat) | con
      \\func f (A : \\Type) : D (A -> A) 5 => con
      """);
    Expression type = ((FunctionDefinition) getDefinition("f")).getResultType();
    Iterator<Expression> iterator = ((DataCallExpression) type).getDefCallArguments().iterator();
    iterator.next();
    assertUnchanged(type);
    SimpleLevelSubstitution substitution = new SimpleLevelSubstitution();
    substitution.add(new ParamLevelVariable("u", 0), new Level(BigInteger.ONE));
    type.accept(new InPlaceLevelSubstVisitor(substitution), null);
    // Throws ConcurrentModificationException if the list of arguments was modified
    iterator.next();
  }
}
