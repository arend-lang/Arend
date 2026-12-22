package org.arend.typechecking;

import org.arend.core.definition.Definition;
import org.arend.error.DummyErrorReporter;
import org.arend.naming.reference.TCDefReferable;
import org.arend.server.ProgressReporter;
import org.arend.server.impl.ArendServerImpl;
import org.arend.term.concrete.Concrete;
import org.arend.typechecking.computation.BooleanCancellationIndicator;
import org.arend.typechecking.computation.CancellationIndicator;
import org.arend.typechecking.computation.UnstoppableCancellationIndicator;
import org.jetbrains.annotations.NotNull;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class ParallelTypecheckingTest extends TypeCheckingTestCase {
  private int typecheck(CancellationIndicator indicator, ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter) {
    return server.getCheckerFor(Collections.singletonList(MODULE)).typecheck(null, DummyErrorReporter.INSTANCE, indicator, progressReporter, 8);
  }

  private int typecheck() {
    return typecheck(UnstoppableCancellationIndicator.INSTANCE, ProgressReporter.empty());
  }

  private List<TCDefReferable> getDefinitions() {
    List<TCDefReferable> result = new ArrayList<>();
    getGroup().traverseGroup(group -> {
      if (group.referable() instanceof TCDefReferable ref && group.definition() != null) result.add(ref);
    });
    return result;
  }

  /** Independent chains: every function depends on the previous one of its chain. */
  private static String chains(int number, int length) {
    StringBuilder builder = new StringBuilder();
    for (int i = 0; i < number; i++) {
      builder.append("\\func f").append(i).append("_0 : Nat => ").append(i).append('\n');
      for (int j = 1; j < length; j++) {
        builder.append("\\lemma f").append(i).append('_').append(j).append(" : f").append(i).append("_0 = ").append(i).append(" => ").append(j == 1 ? "idp" : "f" + i + "_" + (j - 1)).append('\n');
      }
    }
    return builder.toString();
  }

  @Test
  public void allDefinitionsAreChecked() {
    resolveNamesModule(chains(20, 20));
    typecheck();
    assertTrue(getAllErrors().toString(), getAllErrors().isEmpty());
    for (TCDefReferable ref : getDefinitions()) {
      assertEquals(ref.toString(), Definition.TypeCheckingStatus.NO_ERRORS, ref.getTypechecked().status());
    }
    // There is nothing left to check
    typeCheckModule(0);
    assertEquals(0, typecheck());
  }

  @Test
  public void errorsAreReportedInOrder() {
    StringBuilder builder = new StringBuilder();
    for (int i = 0; i < 100; i++) {
      builder.append("\\func g").append(i).append(" : Nat => error").append(i % 2 == 0 ? "" : "' ").append('\n');
    }
    String text = "\\data D\n\\func error : D => {?}\n\\func error' : D => {?}\n" + builder;

    // The error store is not ordered, but errors are passed to reporters in the order of definitions
    List<String> errors = new ArrayList<>();
    ((ArendServerImpl) server).getErrorService().addErrorReporter(error -> errors.add(error.toString()));
    resolveNamesModule(text);
    typecheck();
    List<String> parallel = new ArrayList<>(errors);
    assertEquals(102, parallel.size());

    errors.clear();
    for (TCDefReferable ref : getDefinitions()) ref.setTypechecked(null);
    server.getCheckerFor(Collections.singletonList(MODULE)).typecheck(UnstoppableCancellationIndicator.INSTANCE, ProgressReporter.empty());
    assertEquals(errors, parallel);
  }

  @Test
  public void mutualRecursion() {
    resolveNamesModule("""
      \\func even (n : Nat) : Nat
        | 0 => 1
        | suc n => odd n
      \\func odd (n : Nat) : Nat
        | 0 => 0
        | suc n => even n
      \\func test1 : even 4 = 1 => idp
      \\func test2 : odd 4 = 0 => idp
      \\data D | con1 E
      \\data E | con2 D | con3
      \\func f (d : D) : Nat
        | con1 e => g e
      \\func g (e : E) : Nat
        | con2 d => suc (f d)
        | con3 => 0
      \\func test3 : f (con1 (con2 (con1 con3))) = 1 => idp
      """);
    typecheck();
    typeCheckModule(0);
  }

  @Test
  public void instances() {
    resolveNamesModule("""
      \\class M (E : \\Set) | \\infixl 6 * : E -> E -> E
      \\data Wrap (A : \\Set) | wrap A
      \\instance NatM : M Nat | * => Nat.+
      \\instance WrapM {A : M} : M (Wrap A.E)
        | * => mul
        \\where
          \\func mul (x y : Wrap A.E) : Wrap A.E
            | wrap a, wrap b => wrap (a * b)
      \\func test1 : 2 * 3 = 5 => idp
      \\func test2 : wrap 2 * wrap 1 = wrap 3 => idp
      """);
    typecheck();
    typeCheckModule(0);
  }

  @Test
  public void finishedDefinitionsAreKeptAfterCancellation() {
    resolveNamesModule(chains(10, 50));
    CancellationIndicator indicator = new BooleanCancellationIndicator();
    int[] finished = new int[1];
    typecheck(indicator, new ProgressReporter<>() {
      @Override
      public void beginProcessing(int numberOfItems) {}

      @Override
      public void beginItem(@NotNull List<? extends Concrete.ResolvableDefinition> item) {}

      @Override
      public synchronized void endItem(@NotNull List<? extends Concrete.ResolvableDefinition> item) {
        if (++finished[0] == 100) indicator.cancel();
      }
    });

    int checked = 0;
    for (TCDefReferable ref : getDefinitions()) {
      if (ref.isTypechecked()) {
        checked++;
        assertEquals(Definition.TypeCheckingStatus.NO_ERRORS, ref.getTypechecked().status());
      }
    }
    assertTrue("checked: " + checked, checked >= 100 && checked < 500);

    assertEquals(500 - checked, typecheck());
    typeCheckModule(0);
  }
}
