package org.arend.term.expr.visitor;

import org.arend.core.context.binding.Binding;
import org.arend.core.context.binding.TypedBinding;
import org.arend.core.context.param.DependentLink;
import org.arend.core.context.param.SingleDependentLink;
import org.arend.core.definition.Definition;
import org.arend.core.definition.FunctionDefinition;
import org.arend.core.expr.Expression;
import org.arend.core.expr.FunCallExpression;
import org.arend.core.expr.PathTypeExpression;
import org.arend.core.expr.PiExpression;
import org.arend.core.expr.let.LetClause;
import org.arend.core.expr.visitor.CompareVisitor;
import org.arend.core.subst.Levels;
import org.arend.ext.core.ops.CMP;
import org.arend.prelude.Prelude;
import org.arend.server.ProgressReporter;
import org.arend.typechecking.TypeCheckingTestCase;
import org.arend.typechecking.implicitargs.equations.DummyEquations;
import org.arend.typechecking.computation.UnstoppableCancellationIndicator;
import org.arend.typechecking.result.TypecheckingResult;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.arend.ExpressionFactory.*;
import static org.arend.core.expr.Expression.compare;
import static org.arend.core.expr.ExpressionFactory.*;
import static org.junit.Assert.*;

public class ComparisonTest extends TypeCheckingTestCase {
  @Before
  public void checkPrelude() {
    server.getCheckerFor(Collections.singletonList(Prelude.MODULE_LOCATION)).typecheck(UnstoppableCancellationIndicator.INSTANCE, ProgressReporter.empty());
  }

  @Test
  public void lambdas() {
    SingleDependentLink x = singleParam("x", Nat());
    SingleDependentLink y = singleParam("y", Nat());
    SingleDependentLink xy = singleParam(true, vars("x", "y"), Nat());
    Expression expr1 = Lam(xy, Ref(xy));
    Expression expr2 = Lam(x, Lam(y, Ref(x)));
    assertEquals(expr1, expr2);
  }

  @Test
  public void lambdas2() {
    SingleDependentLink x = singleParam("x", Nat());
    SingleDependentLink yz = singleParam(true, vars("y", "z"), Nat());
    SingleDependentLink xyz = singleParam(true, vars("x", "y", "z"), Nat());
    Expression expr1 = Lam(xyz, Ref(xyz.getNext()));
    Expression expr2 = Lam(x, Lam(yz, Ref(yz)));
    assertEquals(expr1, expr2);
  }

  @Test
  public void lambdasNotEqual() {
    SingleDependentLink x = singleParam("x", Pi(Nat(), Nat()));
    SingleDependentLink xy = singleParam(true, vars("x", "y"), Nat());
    Expression expr1 = Lam(xy, Ref(xy.getNext()));
    Expression expr2 = Lam(x, Ref(x));
    assertNotEquals(expr1, expr2);
  }

  @Test
  public void lambdasImplicit() {
    SingleDependentLink x = singleParam("x", Nat());
    SingleDependentLink y = singleParam("y", Nat());
    SingleDependentLink yImpl = singleParam(false, vars("y"), Nat());
    SingleDependentLink xImpl = singleParam(false, vars("x"), Nat());
    Expression expr1 = Lam(x, Lam(yImpl, Ref(x)));
    Expression expr2 = Lam(xImpl, Lam(y, Ref(xImpl)));
    assertEquals(expr1, expr2);
  }

  @Test
  public void pi() {
    SingleDependentLink x = singleParam("x", Nat());
    SingleDependentLink y = singleParam("y", Nat());
    SingleDependentLink xy = singleParam(true, vars("x", "y"), Nat());
    SingleDependentLink _Impl = singleParam(false, Collections.singletonList(null), Nat());
    Binding A = new TypedBinding("A", Pi(Nat(), Pi(Nat(), Universe(0))));
    Expression expr1 = Pi(xy, Pi(_Impl, Apps(Ref(A), Ref(xy), Ref(xy.getNext()))));
    Expression expr2 = Pi(x, Pi(y, Pi(_Impl, Apps(Ref(A), Ref(x), Ref(y)))));
    assertEquals(expr1, expr2);
  }

  @Test
  public void pi2() {
    SingleDependentLink xy = singleParam(true, vars("x", "y"), Nat());
    SingleDependentLink zw = singleParam(true, vars("z", "w"), Nat());
    SingleDependentLink xyz = singleParam(true, vars("x", "y", "z"), Nat());
    SingleDependentLink ts = singleParam(true, vars("t", "s"), Nat());
    SingleDependentLink wts = singleParam(true, vars("w", "t", "s"), Nat());
    Expression expr1 = Pi(xy, Pi(zw, Pi(ts, Nat())));
    Expression expr2 = Pi(xyz, Pi(wts, Nat()));
    assertEquals(expr1, expr2);
  }

  @Test
  public void pi3() {
    SingleDependentLink xy = singleParam(true, vars("x", "y"), Nat());
    SingleDependentLink zw = singleParam(true, vars("z", "w"), Nat());
    SingleDependentLink ts = singleParam(true, vars("t", "s"), Nat());
    Expression expr1 = Pi(xy, Pi(zw, Pi(ts, Nat())));
    Expression expr2 = Pi(singleParam(null, Nat()), Pi(singleParam(null, Nat()), Pi(singleParam(null, Nat()), Pi(singleParam(null, Nat()), Pi(singleParam(null, Nat()), Pi(singleParam(null, Nat()), Nat()))))));
    assertEquals(expr1, expr2);
  }

  @Test
  public void piNotEquals() {
    SingleDependentLink xy = singleParam(true, vars("x", "y"), Nat());
    SingleDependentLink xyz = singleParam(true, vars("x", "y", "z"), Nat());
    SingleDependentLink zw = singleParam(true, vars("z", "w"), Nat());
    SingleDependentLink w = singleParam("w", Pi(singleParam(null, Nat()), Nat()));
    Expression expr1 = Pi(xy, Pi(zw, Nat()));
    Expression expr2 = Pi(xyz, Pi(w, Nat()));
    assertNotEquals(expr1, expr2);
  }

  @Test
  public void compareLeq() {
    // Expression expr1 = Pi("X", UniverseOld(1), Pi(Index(0), Index(0)));
    // Expression expr2 = Pi("X", UniverseOld(0), Pi(Index(0), Index(0)));
    Expression expr1 = Universe(0);
    Expression expr2 = Universe(1);
    assertTrue(compare(expr1, expr2, null, CMP.LE));
  }

  @Test
  public void compareNotLeq() {
    SingleDependentLink X0 = singleParam("X", Universe(0));
    SingleDependentLink X1 = singleParam("X", Universe(1));
    Expression expr1 = Pi(X0, Pi(singleParam(null, Ref(X0)), Ref(X0)));
    Expression expr2 = Pi(X1, Pi(singleParam(null, Ref(X1)), Ref(X1)));
    assertFalse(compare(expr1, expr2, null, CMP.LE));
  }

  @Test
  public void letsNotEqual() {
    SingleDependentLink y = singleParam("y", Nat());
    LetClause let1 = let("x", Lam(y, Ref(y)));
    Expression expr1 = let(lets(let1), Apps(Ref(let1), Zero()));
    SingleDependentLink y_ = singleParam("y", Universe(0));
    LetClause let2 = let("x", Lam(y_, Ref(y_)));
    Expression expr2 = let(lets(let2), Apps(Ref(let2), Nat()));
    assertNotEquals(expr1, expr2);
  }

  @Test
  public void letsTelesEqual() {
    DependentLink A = param(null, Universe(0));
    SingleDependentLink yz = singleParam(true, vars("y", "z"), Ref(A));
    SingleDependentLink y = singleParam("y", Ref(A));
    SingleDependentLink z = singleParam("z", Ref(A));
    LetClause let1 = let("x", Lam(yz, Ref(A)));
    Expression expr1 = let(lets(let1), Apps(Ref(let1), Zero()));
    LetClause let2 = let("x", Lam(y, Lam(z, Ref(A))));
    Expression expr2 = let(lets(let2), Apps(Ref(let2), Zero()));
    assertEquals(expr1, expr2);
    assertEquals(expr2, expr1);
  }

  @Test
  public void letsNotEquiv() {
    LetClause let1 = let("x", Universe(0));
    Expression expr1 = let(lets(let1), Ref(let1));
    LetClause let2 = let("x", Universe(1));
    Expression expr2 = let(lets(let2), Ref(let2));
    assertNotEquals(expr1, expr2);
  }

  @Test
  public void letsLess() {
    Expression expr1 = let(lets(let("x", Nat())), Universe(0));
    Expression expr2 = let(lets(let("x", Nat())), Universe(1));
    assertTrue(compare(expr1, expr2, null, CMP.LE));
  }

  @Test
  public void letsNested() {
    Definition def1 = typeCheckDef("\\func test => \\let x => 0 \\in \\let y => 1 \\in zero");
    Definition def2 = typeCheckDef("\\func test => \\let | x => 0 | y => 1 \\in zero");
    assertEquals(((FunctionDefinition) def1).getBody(), ((FunctionDefinition) def2).getBody());
  }

  @Test
  public void etaLam() {
    PiExpression type = Pi(singleParam(null, Nat()), PathType(false,
            Lam(singleParam("i", Interval()), Nat()), Zero(), Zero()));
    TypecheckingResult result1 = typeCheckExpr("\\lam a x => path (\\lam i => a x @ i)", Pi(singleParam(null, type), type));
    TypecheckingResult result2 = typeCheckExpr("\\lam a => a", Pi(singleParam(null, type), type));
    assertEquals(result2.expression, result1.expression);
  }

  @Test
  public void etaLamBody() {
    PiExpression type = Pi(singleParam(null, Nat()), PathType(false,
      Lam(singleParam("i", Interval()), Nat()), Zero(), Zero()));
    TypecheckingResult result1 = typeCheckExpr("\\lam a x => path (\\lam i => a x @ i)", Pi(singleParam(null, type), type));
    TypecheckingResult result2 = typeCheckExpr("\\lam a => \\lam x => a x", Pi(singleParam(null, type), type));
    assertEquals(result2.expression, result1.expression);
  }

  @Test
  public void etaPath() {
    SingleDependentLink x = singleParam("x", Nat());
    PathTypeExpression type = PathType(false,
            Lam(singleParam("i", Interval()), Pi(singleParam(null, Nat()), Nat())), Lam(x, Ref(x)), Lam(x, Ref(x)));
    TypecheckingResult result1 = typeCheckExpr("\\lam a => path (\\lam i x => (a @ i) x)", Pi(singleParam(null, type), type));
    TypecheckingResult result2 = typeCheckExpr("\\lam a => a", Pi(singleParam(null, type), type));
    assertEquals(result2.expression, result1.expression);
  }

  @Test
  public void etaTuple() {
    TypecheckingResult result1 = typeCheckExpr("\\lam (p : \\Sigma Nat Nat) => (p.1,p.2)", null);
    TypecheckingResult result2 = typeCheckExpr("\\lam (p : \\Sigma Nat Nat) => p", null);
    assertEquals(result2.expression, result1.expression);
    assertEquals(result1.expression, result2.expression);
  }

  @Test
  public void etaEmptyTuple() {
    TypecheckingResult result1 = typeCheckExpr("\\lam (p : \\Sigma) => p", null);
    TypecheckingResult result2 = typeCheckExpr("\\lam (p : \\Sigma) => ()", null);
    assertEquals(result2.expression, result1.expression);
    assertEquals(result1.expression, result2.expression);
  }

  private boolean nonNormalizingCompareBodies(String name1, String name2) {
    FunctionDefinition def1 = (FunctionDefinition) getDefinition(name1);
    FunctionDefinition def2 = (FunctionDefinition) getDefinition(name2);
    return new CompareVisitor(DummyEquations.getInstance(), CMP.EQ, null).nonNormalizingCompare((Expression) def1.getBody(), (Expression) def2.getBody(), def1.getResultType());
  }

  @Test
  public void proofsAreIgnoredWithoutNormalization() {
    typeCheckModule("""
      \\func f (n : Nat) (\\property p : n = n) : Nat => n
      \\lemma proof1 : 0 = 0 => idp
      \\lemma proof2 : 0 = 0 => idp
      \\func test1 => f 0 proof1
      \\func test2 => f 0 proof2
      \\func test3 => f 0 idp
      """);
    assertTrue(nonNormalizingCompareBodies("test1", "test2"));
    assertTrue(nonNormalizingCompareBodies("test1", "test3"));
  }

  @Test
  public void nonProofsAreNotIgnoredWithoutNormalization() {
    typeCheckModule("""
      \\func f (n : Nat) (\\property p : n = n) : Nat => n
      \\func test1 => f 0 idp
      \\func test2 => f 1 idp
      """);
    assertFalse(nonNormalizingCompareBodies("test1", "test2"));
  }

  @Test
  public void lemmasOfDifferentTypesAreNotEqual() {
    typeCheckModule("""
      \\record R (f : Nat)
      \\lemma lem (n : Nat) : R n \\cowith
      \\func g (r : R) : Nat => r.f
      \\func test1 => g (lem 0)
      \\func test2 => g (lem 1)
      """);
    assertFalse(nonNormalizingCompareBodies("test1", "test2"));
  }

  private static final String BOXED_RECORDS = """
    \\record R (f : Nat)
    \\lemma lem (n : Nat) : R n \\cowith
    \\record P (n : Nat) { \\property r : R n }
    \\record Q (n : Nat) { \\property q : R n }
    """;

  @Test
  public void boxesOfDifferentTypesAreNotEqual() {
    typeCheckModule(BOXED_RECORDS + "\\func test : (\\box (lem 0) : R) = \\box (lem 1) => idp", 1);
  }

  @Test
  public void boxAndLemmaOfDifferentTypesAreNotEqual() {
    typeCheckModule(BOXED_RECORDS + "\\func test : (\\box (lem 0) : R) = lem 1 => idp", 1);
  }

  @Test
  public void propertiesOfDifferentTypesAreNotEqual() {
    typeCheckModule(BOXED_RECORDS + "\\func test (x : P 0) (y : P 1) : (x.r : R) = y.r => idp", 1);
  }

  @Test
  public void differentPropertiesOfDifferentTypesAreNotEqual() {
    typeCheckModule(BOXED_RECORDS + "\\func test (x : P 0) (y : Q 1) : (x.r : R) = y.q => idp", 1);
  }

  @Test
  public void boxedExpressionsOfSameTypeAreEqual() {
    typeCheckModule(BOXED_RECORDS + """
      \\func test1 : (\\box (lem 0) : R) = \\box (lem 0) => idp
      \\func test2 : (\\box (lem 0) : R) = lem 0 => idp
      \\func test3 (x y : P 0) : (x.r : R) = y.r => idp
      \\func test4 (x : P 0) (y : Q 0) : (x.r : R) = y.q => idp
      \\func test5 (n : Nat) (p q : R n) : (\\box p : R) = \\box q => idp
      \\func test6 (p q : 0 = 0) : (\\box p) = \\box q => idp
      """);
  }

  @Test
  public void nestedConstructorsWithoutNormalization() {
    SingleDependentLink xy = singleParam(true, vars("x", "y"), Nat());
    CompareVisitor visitor = new CompareVisitor(DummyEquations.getInstance(), CMP.EQ, null);
    Expression expr = plusZero(Suc(Suc(Suc(Ref(xy)))));
    assertTrue(visitor.nonNormalizingCompare(expr, plusZero(Suc(Suc(Suc(Ref(xy))))), Nat()));
    assertFalse(visitor.nonNormalizingCompare(expr, plusZero(Suc(Suc(Suc(Ref(xy.getNext()))))), Nat()));
    assertFalse(visitor.nonNormalizingCompare(expr, plusZero(Suc(Suc(Ref(xy)))), Nat()));
  }

  @Test
  public void fieldsWithoutNormalization() {
    typeCheckModule("""
      \\record R (A : \\Type)
      \\func D (A : \\Type) : \\Type => A
      \\func inst : R Nat \\cowith
      \\func const => D Nat
      \\func variable (x : R Nat) => D x.A
      \\func function => D (R.A {inst})
      \\func neutral (x : R) => D x.A
      \\func other (x : R Int) => D x.A
      """);
    CompareVisitor visitor = new CompareVisitor(DummyEquations.getInstance(), CMP.EQ, null);
    assertTrue(visitor.nonNormalizingCompare(getBody("variable"), getBody("const"), null));
    assertTrue(visitor.nonNormalizingCompare(getBody("const"), getBody("function"), null));
    assertFalse(visitor.nonNormalizingCompare(getBody("neutral"), getBody("const"), null));
    assertFalse(visitor.nonNormalizingCompare(getBody("other"), getBody("const"), null));
  }

  private Expression getBody(String name) {
    return (Expression) ((FunctionDefinition) getDefinition(name)).getBody();
  }

  private static Expression plusZero(Expression expr) {
    return FunCallExpression.make(Prelude.PLUS, Levels.EMPTY, new ArrayList<>(List.of(expr, Zero())));
  }
}
