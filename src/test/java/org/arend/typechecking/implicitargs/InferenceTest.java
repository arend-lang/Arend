package org.arend.typechecking.implicitargs;

import org.arend.core.expr.visitor.SizeExpressionVisitor;
import org.arend.typechecking.TypeCheckingTestCase;
import org.junit.Test;

import static org.arend.Matchers.goal;
import static org.arend.Matchers.typeMismatchError;
import static org.junit.Assert.assertTrue;

public class InferenceTest extends TypeCheckingTestCase {
  @Test
  public void doubleGoalTest() {
    typeCheckModule("""
      \\data B | t | f
      \\data D Nat | con Nat
      \\func h : D 0 => con (\\case t \\with {
        | t => {?}
        | f => {?}
      })
      """, 2);
    assertThatErrorsAre(goal(0), goal(0));
  }

  @Test
  public void inferTailConstructor1() {
    typeCheckModule("""
      \\data D (n : Nat) {k : Nat} (m : Nat) | con
      \\func f : D 0 {1} 2 => con
      """);
  }

  @Test
  public void inferTailConstructor2() {
    typeCheckModule("""
      \\data D (n : Nat) {k : Nat} (m : Nat) | con
      \\func f : \\Pi {m : Nat} -> D 0 {1} m => con
      """);
  }

  @Test
  public void inferTailConstructor3() {
    typeCheckModule("""
      \\data D (n : Nat) {k : Nat} (m : Nat) | con
      \\func f : \\Pi {k m : Nat} -> D 0 {k} m => con
      """);
  }

  @Test
  public void inferTailConstructor4() {
    typeCheckModule("""
      \\data D (n : Nat) {k : Nat} (m : Nat) | con
      \\func f : \\Pi {n k m : Nat} -> D n {k} m => con
      """);
  }

  @Test
  public void inferConstructor1a() {
    typeCheckModule("""
      \\data D (n : Nat) {k : Nat} (m : Nat) | con (k = m)
      \\func f => con {0} (path (\\lam _ => 1))
      """);
  }

  @Test
  public void inferConstructor1b() {
    typeCheckModule("""
      \\data D (n : Nat) {k : Nat} (m : Nat) | con (n = k) (k = m)
      \\func f => con {0} idp idp
      """);
  }

  @Test
  public void inferConstructor2a() {
    typeCheckModule("""
      \\data D (n : Nat) {k : Nat} (m : Nat) | con (k = m)
      \\func f => con {0} (path (\\lam _ => 1))
      """);
  }

  @Test
  public void inferConstructor2b() {
    typeCheckModule("""
      \\data D (n : Nat) {k : Nat} (m : Nat) | con (n = k) (k = m)
      \\func f => con {0} idp idp
      """);
  }

  @Test
  public void inferConstructor3() {
    typeCheckModule("""
      \\data D (n : Nat) {k : Nat} (m : Nat) | con (n = k) (k = n)
      \\func f => con {0} idp idp
      """, 1);
  }

  @Test
  public void equations() {
    typeCheckModule("""
      \\data E (A B : \\Type) | inl A | inr B
      \\data Empty : \\Prop
      \\func neg (A : \\Type) => A -> Empty
      \\func test (A : \\Type) => E (neg A) A
      """);
  }

  @Test
  public void classIntersection() {
    typeCheckModule("""
      \\class C (x y : Nat)
      \\func f (c1 : C 1) (c2 : C 2) (p : c1 = c2) => p
      """);
  }

  @Test
  public void tailInField() {
    typeCheckModule("""
      \\class C (E : \\Type)
        | \\infix 4 ~ : E -> E -> \\Type
        | refl {e : E} : e ~ e
        | \\infixr 8 * {x y z : E} : x ~ y -> y ~ z -> x ~ z
      \\func f {X : C} {x y : X} (p : x ~ y) => p * refl
      """);
  }

  @Test
  public void functionTest() {
    typeCheckModule("""
      \\func f {A : \\Type} {B : A -> \\Type} (p : \\Sigma (x : A) (B x)) => p.1
      \\func test {A : \\Type} {B : A -> \\Type} (p : \\Sigma (x : A) (B x)) => f p
      """);
  }

  @Test
  public void functionTest2() {
    typeCheckModule("""
      \\func f {A : \\Type} {B : A -> \\Type} {C : \\Pi (a : A) -> B a -> \\Type} (p : \\Sigma (x : A) (y : B x) (C x y)) => p.1
      \\func test {A : \\Type} {B : A -> \\Type} {C : \\Pi (a : A) -> B a -> \\Type} (p : \\Sigma (x : A) (y : B x) (C x y)) => f p
      """);
  }

  @Test
  public void uniqueInference() {
    typeCheckModule("""
      \\func f {x : \\Sigma} (y : Nat) => y
      \\func test => f 0
      """);
  }

  @Test
  public void uniqueInference2() {
    typeCheckModule("""
      \\record R (a b : Nat)
      \\func f {x : R 3 4} (y : Nat) => y
      \\func test => f 0
      """);
  }

  @Test
  public void upperBoundDependentImplementation() {
    typeCheckModule("""
      \\data Empty
      \\func absurd {A : \\Type} (x : Empty) : A
      \\record R (A : \\Type) (B : A -> \\Type)
      \\class Cat (Ob : \\Type) | Hom : Ob -> Ob -> \\Type
      \\class P {J : \\Type} {D : Cat} (G : J -> D) (\\classifying apex : D) | proj (j : J) : Hom apex (G j)
      \\func D : Cat \\cowith | Ob => \\Set0 | Hom X Y => R X (\\lam _ => Y)
      \\func test : P {Empty} {D} absurd \\cowith | apex => Nat | proj => absurd
      """, 1);
  }

  @Test
  public void upperBoundDependentImplementation2() {
    typeCheckModule("""
      \\data Empty
      \\func absurd {A : \\Type} (x : Empty) : A
      \\record R (A : \\Type) (B : A -> \\Type)
      \\class Cat (Ob : \\Type) | Hom : Ob -> Ob -> \\Type
      \\class P {J : \\Type} {D : Cat} (G : J -> D) (\\classifying apex : D) | proj (j : J) : Hom apex (G j)
      \\func D : Cat \\cowith | Ob => \\Set0 | Hom X Y => R X (\\lam _ => Y)
      \\func test : P {Empty} {D} absurd \\cowith | apex => Nat | proj j => absurd j
      """);
  }

  // The type of the variable for Z refers to the variable itself after R is solved; this used to cause a stack overflow.
  // The call is actually correct, so it is fine if this test stops producing an error.
  @Test
  public void selfReferringTypeTest() {
    typeCheckModule("""
      \\record F (C : Nat) (m : Nat)
      \\record Site (P : Nat) (R : F P) { \\property q : P = P }
      \\record Sub (X : Site) (RZ : F X.P) (Z : Site X.P RZ)
      \\func lem {X : Site} {RZ : F X.P} {Z : Site X.P RZ} {i : Sub X RZ Z} : Nat => 0
      \\func test {X : Site} {RZ : F X.P} {Z : Site X.P RZ} (i : Sub X RZ Z) => lem {X} {_} {_} {i}
      """, 1);
    assertThatErrorsAre(typeMismatchError());
  }

  // Predicates should not be unfolded when an equation is solved; otherwise, the size of the solution is exponential in this example.
  @Test
  public void foldedPredicateTest() {
    typeCheckModule("""
      \\record Subset (E : \\Set) (contains : E -> \\Prop)
      \\data And (A B : \\Prop) | and A B
      \\func power (I : Subset Nat) (n : Nat) : Subset Nat \\elim n
        | 0 => I
        | suc n => \\new Subset Nat (\\lam x => And (Subset.contains {power I n} x) (Subset.contains {power I n} x))
      \\func trans {A : \\Type} {a a' a'' : A} (p : a = a') (q : a' = a'') : a = a'' \\elim q
        | idp => p
      \\data Box (I : Subset Nat) (n : Nat) | box (\\Pi (x : Nat) -> Subset.contains {power I n} x -> Nat)
      \\func box-idp (I : Subset Nat) (n : Nat) (f : \\Pi (x : Nat) -> Subset.contains {power I n} x -> Nat) : box {I} {n} f = box f => idp
      \\func test (I : Subset Nat) => trans (box-idp I 8 (\\lam x _ => x)) idp
      """);
    int size = SizeExpressionVisitor.getSize(getDefinition("test"));
    assertTrue("size: " + size, size < 200);
  }
}
