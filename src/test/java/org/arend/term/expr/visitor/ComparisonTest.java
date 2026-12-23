package org.arend.term.expr.visitor;

import org.arend.core.context.binding.Binding;
import org.arend.core.context.binding.TypedBinding;
import org.arend.core.context.binding.TypedEvaluatingBinding;
import org.arend.core.context.param.DependentLink;
import org.arend.core.context.param.SingleDependentLink;
import org.arend.core.definition.Definition;
import org.arend.core.definition.FunctionDefinition;
import org.arend.core.expr.Expression;
import org.arend.core.expr.FunCallExpression;
import org.arend.core.expr.PathTypeExpression;
import org.arend.core.expr.PiExpression;
import org.arend.core.expr.ReferenceExpression;
import org.arend.core.expr.SigmaExpression;
import org.arend.core.expr.TupleExpression;
import org.arend.core.expr.let.LetClause;
import org.arend.core.expr.visitor.CompareVisitor;
import org.arend.core.expr.visitor.ComparisonProfiler;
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

  @Test
  public void aliasesWithoutNormalization() {
    typeCheckModule("""
      \\record R (A : \\Type) (a : A)
      \\func D (r : R) : \\Type => r.A
      \\func base (n : Nat) : R \\cowith | A => Nat | a => n
      \\func alias (n : Nat) : R => base (suc n)
      \\func alias2 (n : Nat) : R => alias (suc n)
      \\func alias3 (n : Nat) : R => base (suc (suc n))
      \\sfunc strict (n : Nat) : R => base (suc n)
      \\func t1 (n : Nat) => D (alias n)
      \\func t2 (n : Nat) => D (alias2 n)
      \\func t3 (n : Nat) => D (alias3 n)
      \\func t4 (n : Nat) => D (base (suc n))
      \\func t5 (n : Nat) => D (strict n)
      """);
    CompareVisitor visitor = new CompareVisitor(DummyEquations.getInstance(), CMP.EQ, null);
    assertTrue(compareBodies(visitor, "t1", "t4"));
    assertTrue(compareBodies(visitor, "t4", "t1"));
    assertTrue(compareBodies(visitor, "t2", "t3"));
    assertFalse(compareBodies(visitor, "t1", "t2"));
    assertFalse(compareBodies(visitor, "t4", "t5"));
  }

  @Test
  public void aliasesAreEqual() {
    typeCheckModule("""
      \\record R (a b : Nat)
      \\func base (n : Nat) : R \\cowith | a => n | b => 0
      \\func alias (n : Nat) : R => base (suc n)
      \\func alias2 (n : Nat) : R => alias (suc n)
      \\func test1 (n : Nat) : alias n = {R} base (suc n) => idp
      \\func test2 (n : Nat) : alias2 n = {R} base (suc (suc n)) => idp
      """);
  }

  @Test
  public void aliasesAreNotEqual() {
    typeCheckModule("""
      \\record R (a b : Nat)
      \\func base (n : Nat) : R \\cowith | a => n | b => 0
      \\func alias (n : Nat) : R => base (suc n)
      \\func test (n : Nat) : alias n = {R} base n => idp
      """, 1);
  }

  // Levels should not be equated if it is enough to compare them
  @Test
  public void levelsAreNotEquated() {
    typeCheckModule("""
      \\func F.{u} (A : \\Type u) => A
      \\func test.{u} (A : \\Type u) (x : F.{u} A) : F.{\\suc u} A => x
      \\func test2.{u} (f : \\Type (\\suc u) -> Nat) (A : \\Type u) => f A
      """);
  }

  @Test
  public void eliminationsWithoutNormalization() {
    typeCheckModule("""
      \\func D (n : Nat) : \\Type => n = n
      \\func pair (n : Nat) : \\Sigma Nat Nat => (suc n, n)
      \\func t1 (n : Nat) => D (pair n).1
      \\func t2 (n : Nat) => D (suc n)
      \\func t3 (n : Nat) => D (pair n).2
      """);
    CompareVisitor visitor = new CompareVisitor(DummyEquations.getInstance(), CMP.EQ, null);
    assertTrue(compareBodies(visitor, "t1", "t2"));
    assertTrue(compareBodies(visitor, "t2", "t1"));
    assertFalse(compareBodies(visitor, "t3", "t2"));
  }

  // The head of an evaluated projection should not be unfolded if the other expression has the same head
  @Test
  public void eliminationsAreEvaluatedOnlyToHead() {
    typeCheckModule("""
      \\func D (n : Nat) : \\Type => n = n
      \\func next (n : Nat) => suc n
      \\func pair (n : Nat) : \\Sigma Nat (Nat -> Nat) => (next n, \\lam m => next m)
      \\record R (x : Nat)
      \\func rec (n : Nat) : R \\cowith | x => next n
      \\func t1 (n : Nat) => D (pair n).1
      \\func t2 (n : Nat) => D ((pair n).2 n)
      \\func t3 (n : Nat) => D (R.x {rec n})
      \\func t4 (n : Nat) => D (next n)
      \\func t5 (n : Nat) => D (next (next n))
      \\func t6 (n : Nat) => D (suc n)
      """);
    CompareVisitor visitor = new CompareVisitor(DummyEquations.getInstance(), CMP.EQ, null);
    for (String name : List.of("t1", "t2", "t3")) {
      assertTrue(name, compareBodies(visitor, name, "t4"));
      assertTrue(name, compareBodies(visitor, "t4", name));
      assertFalse(name, compareBodies(visitor, name, "t5"));
    }
    // If the heads are different, then the evaluated expression should be normalized
    for (String name : List.of("t1", "t2")) {
      assertTrue(name, compareBodies(visitor, name, "t6"));
      assertTrue(name, compareBodies(visitor, "t6", name));
    }
  }

  // This happens when \new R { | A => b.A | a => b.a } is double-checked: the fields of \this are compared with the fields of b
  @Test
  public void knownInstancesWithoutNormalization() {
    typeCheckModule("""
      \\record R (A : \\Type) (a : A)
      \\record S \\extends R | b : A
      \\func D (n : Nat) : \\Type => n = n
      \\func E (r : R) : \\Type => r.a = r.a
      \\func fields (y : R Nat) (x : R Nat y.a) => (D y.a, D x.a)
      \\func variable (y : R Nat) (x : R Nat y.a) => (E y, E x)
      \\func subclass (y : S Nat) (x : R Nat y.a) => (E y, E x)
      \\func new (y : R Nat) => (E y, E (\\new R Nat y.a))
      \\func news (n : Nat) => (E (\\new R Nat n), E (\\new R Nat n))
      \\func fields' (y z : R Nat) (x : R Nat y.a) => (D z.a, D x.a)
      \\func variable' (y z : R Nat) (x : R Nat y.a) => (E z, E x)
      \\func new' (y : R Nat) => (E y, E (\\new R Nat (suc y.a)))
      \\func news' (n : Nat) => (E (\\new R Nat n), E (\\new R Nat (suc n)))
      \\func unknown (y z : R Nat) => (E y, E z)
      """);
    for (String name : List.of("fields", "variable", "subclass", "new", "news")) {
      assertTrue(name, compareComponents(name, false));
      assertTrue(name, compareComponents(name, true));
    }
    for (String name : List.of("fields'", "variable'", "new'", "news'", "unknown")) {
      assertFalse(name, compareComponents(name, false));
      assertFalse(name, compareComponents(name, true));
    }
  }

  // Without the evaluation of field calls, both expressions would be normalized
  @Test
  public void eliminationAbbreviationsWithoutNormalization() {
    typeCheckModule("""
      \\record F (fun : Nat -> Nat)
      \\record R (f : F)
      \\func D (n : Nat) : \\Type => n = n
      \\func zero (r : R) => r.f.fun 0
      \\func alias (r : R) => zero r
      \\func one (r : R) => r.f.fun 1
      \\func proj (s : \\Sigma (\\Sigma Nat Nat) Nat) => s.1
      \\func test1 (r : R) => (D (r.f.fun 0), D (zero r))
      \\func test2 (r : R) => (D (r.f.fun 0), D (alias r))
      \\func test3 (s : \\Sigma (\\Sigma Nat Nat) Nat) => (D s.1.2, D (proj s).2)
      \\func test4 (r : R) => (D (r.f.fun 0), D (one r))
      \\func test5 (s : \\Sigma (\\Sigma Nat Nat) Nat) => (D s.1.1, D (proj s).2)
      """);
    for (String name : List.of("test1", "test2", "test3")) {
      assertTrue(name, compareComponents(name, false));
      assertTrue(name, compareComponents(name, true));
    }
    for (String name : List.of("test4", "test5")) {
      assertFalse(name, compareComponents(name, false));
      assertFalse(name, compareComponents(name, true));
    }
  }

  // The values of fields may contain the instance itself
  @Test
  public void selfReferringInstancesWithoutNormalization() {
    typeCheckModule("""
      \\record R (n : Nat) (f : Nat)
      \\func field (r : R) => r.n
      \\func E (r : R) : \\Type => r.f = r.f
      \\func inst (k : Nat) : R \\cowith | n => k | f => field (\\new R k 0)
      \\func test1 (k : Nat) => (E (inst k), E (\\new R k (field (\\new R k 0))))
      \\func test2 (k : Nat) => (E (inst (suc k)), E (\\new R k (field (\\new R k 0))))
      """);
    assertTrue(compareComponents("test1", false));
    assertTrue(compareComponents("test1", true));
    assertFalse(compareComponents("test2", false));
    assertFalse(compareComponents("test2", true));
  }

  private boolean compareComponents(String name, boolean swap) {
    List<Expression> fields = ((TupleExpression) getBody(name)).getFields();
    return new CompareVisitor(DummyEquations.getInstance(), CMP.EQ, null).nonNormalizingCompare(fields.get(swap ? 1 : 0), fields.get(swap ? 0 : 1), null);
  }

  @Test
  public void letVariablesWithoutNormalization() {
    typeCheckModule("""
      \\func D (n : Nat) : \\Type => n = n
      \\func t1 (n : Nat) => D (suc n)
      """);
    CompareVisitor visitor = new CompareVisitor(DummyEquations.getInstance(), CMP.EQ, null);
    FunctionDefinition def = (FunctionDefinition) getDefinition("t1");
    Expression param = new ReferenceExpression(def.getParameters());
    Expression x = new ReferenceExpression(new TypedEvaluatingBinding("x", Suc(param), Nat()));
    Expression y = new ReferenceExpression(new TypedEvaluatingBinding("y", x, Nat()));
    Expression z = new ReferenceExpression(new TypedEvaluatingBinding("z", param, Nat()));
    Expression body = getBody("t1");
    FunctionDefinition d = (FunctionDefinition) getDefinition("D");
    assertTrue(visitor.nonNormalizingCompare(body, FunCallExpression.make(d, Levels.EMPTY, new ArrayList<>(List.of(x))), null));
    assertTrue(visitor.nonNormalizingCompare(FunCallExpression.make(d, Levels.EMPTY, new ArrayList<>(List.of(y))), body, null));
    assertFalse(visitor.nonNormalizingCompare(body, FunCallExpression.make(d, Levels.EMPTY, new ArrayList<>(List.of(z))), null));
  }

  // The comparison of D ?m and D n fails without normalization, but it succeeds after ?m is solved, so the second occurrence of E should not be unfolded.
  @Test
  public void failuresAreForgottenAfterVariablesAreSolved() {
    ComparisonProfiler.start(1);
    try {
      typeCheckModule("""
        \\func D (n : Nat) : \\Type => n = n
        \\func E (A : \\Type) : \\Type => \\Sigma A Nat
        \\func G (A : \\Type) : \\Type => \\Sigma (E A) (E A)
        \\func f {m : Nat} (x : G (D m)) => m
        \\func test (n : Nat) (x : G (D n)) => f x
        """);
      // Prelude may be loaded by this test, so its entries are ignored
      List<ComparisonProfiler.Entry> entries = ComparisonProfiler.takeEntries().stream().filter(entry -> String.valueOf(entry.position()).startsWith("$TestCase$")).toList();
      assertEquals(1, entries.size());
      assertEquals(2, entries.getFirst().steps()); // G and the first occurrence of E
    } finally {
      ComparisonProfiler.stop();
    }
  }

  @Test
  public void profilerTest() {
    typeCheckModule("""
      \\func f (n : Nat) : Nat | 0 => 0 | suc n => suc (f n)
      \\func t1 => f 1
      \\func t2 => suc (f 0)
      """);
    ComparisonProfiler.start(1);
    try {
      CompareVisitor visitor = new CompareVisitor(DummyEquations.getInstance(), CMP.EQ, null);
      assertTrue(visitor.normalizedCompare(new TupleExpression(List.of(getBody("t1")), new SigmaExpression(singleParam(null, Nat()))), new TupleExpression(List.of(getBody("t2")), new SigmaExpression(singleParam(null, Nat()))), null, true));
      List<ComparisonProfiler.Entry> entries = ComparisonProfiler.takeEntries();
      assertEquals(1, entries.size());
      assertEquals(List.of(new ComparisonProfiler.Mismatch("f", "Nat.suc", "", 1)), entries.getFirst().mismatches());
      assertTrue(ComparisonProfiler.takeEntries().isEmpty());
    } finally {
      ComparisonProfiler.stop();
    }
  }

  private boolean compareBodies(CompareVisitor visitor, String name1, String name2) {
    FunctionDefinition def1 = (FunctionDefinition) getDefinition(name1);
    FunctionDefinition def2 = (FunctionDefinition) getDefinition(name2);
    Expression body2 = ((Expression) def2.getBody()).subst(def2.getParameters(), new ReferenceExpression(def1.getParameters()));
    return visitor.nonNormalizingCompare((Expression) def1.getBody(), body2, null);
  }

  private Expression getBody(String name) {
    return (Expression) ((FunctionDefinition) getDefinition(name)).getBody();
  }

  private static Expression plusZero(Expression expr) {
    return FunCallExpression.make(Prelude.PLUS, Levels.EMPTY, new ArrayList<>(List.of(expr, Zero())));
  }
}
