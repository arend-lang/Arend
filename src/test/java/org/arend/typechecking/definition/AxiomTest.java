package org.arend.typechecking.definition;

import org.arend.Matchers;
import org.arend.core.definition.Definition;
import org.arend.core.definition.FunctionDefinition;
import org.arend.ext.core.definition.CoreFunctionDefinition;
import org.arend.typechecking.TypeCheckingTestCase;
import org.arend.typechecking.error.local.LevelMismatchError;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class AxiomTest extends TypeCheckingTestCase {
  @Test
  public void axiomTest() {
    Definition def = typeCheckDef("\\axiom test (x : Nat) : x = x");
    assertTrue(((FunctionDefinition) def).isAxiom());
    assertEquals(CoreFunctionDefinition.Kind.LEMMA, ((FunctionDefinition) def).getKind());
    assertEquals(Definition.TypeCheckingStatus.NO_ERRORS, def.status());
  }

  @Test
  public void notPropTest() {
    typeCheckDef("\\axiom test (x : Nat) : Nat", 1);
    assertThatErrorsAre(Matchers.typecheckingError(LevelMismatchError.class));
  }

  @Test
  public void implementedAxiomTest() {
    Definition def = typeCheckDef("\\axiom test (x : Nat) : x = x => idp");
    assertTrue(((FunctionDefinition) def).isAxiom());
    assertEquals(CoreFunctionDefinition.Kind.LEMMA, ((FunctionDefinition) def).getKind());
    assertEquals(Definition.TypeCheckingStatus.NO_ERRORS, def.status());
    assertEquals(Collections.singleton(def), def.getAxioms());
    assertEquals(Collections.emptySet(), ((FunctionDefinition) def).getAxiomImplementation());
  }

  @Test
  public void implementedAxiomElimTest() {
    Definition def = typeCheckDef("""
      \\axiom test (x : Nat) : x = x \\elim x
        | 0 => idp
        | suc x => idp
      """);
    assertTrue(((FunctionDefinition) def).isAxiom());
    assertEquals(Definition.TypeCheckingStatus.NO_ERRORS, def.status());
  }

  @Test
  public void implementedAxiomNotPropTest() {
    typeCheckDef("\\axiom test (x : Nat) : Nat => x", 1);
    assertThatErrorsAre(Matchers.typecheckingError(LevelMismatchError.class));
  }

  @Test
  public void implementedAxiomMissingClausesTest() {
    typeCheckDef("\\axiom test (x : Nat) : x = x \\elim x | 0 => idp", 1);
  }

  @Test
  public void hiddenImplementationTest() {
    typeCheckModule("""
      \\axiom choice (x : Nat) : x = x
      \\axiom lem (x : Nat) : x = x => choice x
      \\lemma foo => lem 3
      \\lemma bar => (lem 3, choice 3)
      \\lemma baz => (foo, choice 3)
      """);
    assertEquals(Collections.singleton(getDefinition("lem")), getDefinition("lem").getAxioms());
    assertEquals(Collections.singleton(getDefinition("choice")), ((FunctionDefinition) getDefinition("lem")).getAxiomImplementation());
    assertEquals(Collections.singleton(getDefinition("lem")), getDefinition("foo").getAxioms());
    assertEquals(Collections.singleton(getDefinition("choice")), getDefinition("bar").getAxioms());
    assertEquals(Collections.singleton(getDefinition("choice")), getDefinition("baz").getAxioms());
  }

  @Test
  public void severalDependenciesTest() {
    typeCheckModule("""
      \\axiom choice (x : Nat) : x = x
      \\axiom ext (x : Nat) : x = x
      \\axiom lem (x : Nat) : x = x => \\let t => ext x \\in choice x
      \\lemma foo => (lem 3, choice 3)
      \\lemma bar => (lem 3, choice 3, ext 3)
      """);
    assertEquals(new HashSet<>(Arrays.asList(getDefinition("choice"), getDefinition("ext"))), ((FunctionDefinition) getDefinition("lem")).getAxiomImplementation());
    assertEquals(new HashSet<>(Arrays.asList(getDefinition("lem"), getDefinition("choice"))), getDefinition("foo").getAxioms());
    assertEquals(new HashSet<>(Arrays.asList(getDefinition("choice"), getDefinition("ext"))), getDefinition("bar").getAxioms());
  }

  @Test
  public void chainTest() {
    typeCheckModule("""
      \\axiom a (x : Nat) : x = x
      \\axiom b (x : Nat) : x = x => a x
      \\axiom c (x : Nat) : x = x => b x
      \\lemma foo => c 3
      \\lemma bar => (c 3, a 3)
      \\lemma baz => (c 3, b 3)
      """);
    assertEquals(Collections.singleton(getDefinition("b")), ((FunctionDefinition) getDefinition("c")).getAxiomImplementation());
    assertEquals(Collections.singleton(getDefinition("c")), getDefinition("foo").getAxioms());
    assertEquals(Collections.singleton(getDefinition("a")), getDefinition("bar").getAxioms());
    assertEquals(Collections.singleton(getDefinition("b")), getDefinition("baz").getAxioms());
  }

  @Test
  public void headerDependencyTest() {
    typeCheckModule("""
      \\axiom axiom1 (x : Nat) : x = x
      \\axiom axiom3 (x : Nat) : x = x
      \\axiom axiom2 (x : Nat) : axiom1 x = axiom1 x => \\let t => axiom3 x \\in idp
      \\axiom axiom4 (x : Nat) : axiom1 x = axiom1 x => idp
      \\lemma foo => axiom2 3
      \\lemma bar => axiom4 3
      """);
    Set<Definition> axioms = new HashSet<>(Arrays.asList(getDefinition("axiom1"), getDefinition("axiom2")));
    assertEquals(axioms, getDefinition("axiom2").getAxioms());
    assertEquals(axioms, getDefinition("foo").getAxioms());
    // axiom4 is implemented using only axiom1
    assertEquals(Collections.singleton(getDefinition("axiom1")), getDefinition("bar").getAxioms());
  }

  @Test
  public void trivialImplementationTest() {
    typeCheckModule(
      "\\axiom triv (x : Nat) : x = x => idp\n" +
      "\\lemma foo => triv 3");
    assertEquals(Collections.emptySet(), getDefinition("foo").getAxioms());
  }

  @Test
  public void dependenciesTest() {
    typeCheckModule("""
      \\axiom axiom1 (x : Nat) : x = x
      \\axiom axiom2 (x : Nat) : x = x
      \\lemma foo => axiom1 3
      \\lemma bar => axiom2 3
      \\lemma baz => (foo,bar)
      """);
    assertEquals(Collections.singleton(getDefinition("axiom1")), getDefinition("foo").getAxioms());
    assertEquals(Collections.singleton(getDefinition("axiom2")), getDefinition("bar").getAxioms());
    assertEquals(new HashSet<>(Arrays.asList(getDefinition("axiom1"), getDefinition("axiom2"))), getDefinition("baz").getAxioms());
  }

  @Test
  public void axiomDependencyTest() {
    typeCheckModule(
      "\\axiom axiom1 (x : Nat) : x = x\n" +
      "\\axiom axiom2 (x : Nat) : axiom1 x = axiom1 x");
    assertEquals(new HashSet<>(Arrays.asList(getDefinition("axiom1"), getDefinition("axiom2"))), getDefinition("axiom2").getAxioms());
  }

  @Test
  public void mutuallyRecursiveTest() {
    typeCheckModule("""
      \\axiom axiom1 (x : Nat) : x = x
      \\axiom axiom2 (x : Nat) : x = x
      \\lemma foo (n : Nat) : 0 = 0
        | 0 => axiom1 0
        | suc n => bar n
      \\lemma bar (n : Nat) : 0 = 0
        | 0 => axiom2 0
        | suc n => foo n
      """);
    Set<Definition> axioms = new HashSet<>(Arrays.asList(getDefinition("axiom1"), getDefinition("axiom2")));
    assertEquals(axioms, getDefinition("foo").getAxioms());
    assertEquals(axioms, getDefinition("bar").getAxioms());
  }

  @Test
  public void mutuallyRecursiveTest2() {
    typeCheckModule("""
      \\axiom axiom (x : Nat) (d : D) : x = x
      \\data D : \\Set0
        | con1
        | con2 (axiom 0 con1 = idp) (foo 0 con1 = idp)
      \\lemma foo (n : Nat) (d : D) : 0 = 0 \\elim n
        | 0 => idp
        | suc n => idp
      """);
    Set<Definition> axioms = Collections.singleton(getDefinition("axiom"));
    assertEquals(axioms, getDefinition("axiom").getAxioms());
    assertEquals(axioms, getDefinition("D").getAxioms());
    assertEquals(axioms, getDefinition("foo").getAxioms());
  }
}
