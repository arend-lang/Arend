package org.arend.typechecking.doubleChecker;

import org.arend.core.context.param.DependentLink;
import org.arend.core.context.param.TypedSingleDependentLink;
import org.arend.core.definition.FunctionDefinition;
import org.arend.core.expr.*;
import org.arend.core.sort.Sort;
import org.arend.ext.core.context.BindingVariance;
import org.arend.ext.error.GeneralError;
import org.arend.ext.error.ListErrorReporter;
import org.arend.ext.error.LocalError;
import org.arend.naming.reference.TCDefReferable;
import org.arend.server.ProgressReporter;
import org.arend.typechecking.TypeCheckingTestCase;
import org.arend.typechecking.implicitargs.equations.DummyEquations;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

public class ParallelCoreCheckerTest extends TypeCheckingTestCase {
  private List<TCDefReferable> getDefinitions() {
    List<TCDefReferable> result = new ArrayList<>();
    getGroup().traverseGroup(group -> {
      if (group.referable() instanceof TCDefReferable ref && ref.getTypechecked() != null) {
        result.add(ref);
      }
    });
    return result;
  }

  @Test
  public void covariantParametersAreNotModified() {
    typeCheckModule("""
      \\data Empty
      \\func g (e : Empty) : Nat => 0
      \\lemma f (x y :+ Empty) : Nat \\level+ (\\lam h tl tr => \\case (h dleft).1) => g x
      \\lemma elim (x :+ Empty) : Nat \\level+ (\\lam h tl tr => \\case h dleft) \\elim x
      \\lemma use (C : \\Cat0) (p : C -> Empty) (c : C) => f (p c) (p c)
      """);

    // The same definitions are checked many times by different threads, so that any modification of their parameters is likely to be seen
    List<GeneralError> errors = new ArrayList<>();
    try (ParallelCoreChecker checker = new ParallelCoreChecker(8, ProgressReporter.empty())) {
      List<ParallelCoreChecker.Batch> batches = new ArrayList<>();
      for (int i = 0; i < 200; i++) {
        batches.add(checker.submit(getDefinitions()));
      }
      for (ParallelCoreChecker.Batch batch : batches) {
        assertTrue(batch.await(new ListErrorReporter(errors)));
      }
    }

    assertTrue(errors.toString(), errors.isEmpty());
    DependentLink param = getDefinition("f").getParameters();
    assertEquals(BindingVariance.COVARIANT, param.getVariance());
    assertEquals(BindingVariance.COVARIANT, param.getNext().getVariance());
  }

  @Test
  public void recursiveCallsUseInvariantParameters() {
    typeCheckModule("""
      \\data Empty
      \\func rec (n : Nat) (x : Empty) : Nat => 0
      \\lemma f (n : Nat) (x :+ Empty) : Nat \\level+ (\\lam h tl tr => \\case h dleft) => rec n x
      """);
    FunctionDefinition f = (FunctionDefinition) getDefinition("f");
    DependentLink x = f.getParameters().getNext();

    // \\lam (y :+ Empty) => f 0 y
    TypedSingleDependentLink y = new TypedSingleDependentLink(true, "y", x.getType(), false, BindingVariance.COVARIANT);
    LamExpression lam = new LamExpression(y, FunCallExpression.make(f, f.makeIdLevels(), Arrays.asList(ExpressionFactory.Zero(), new ReferenceExpression(y))));

    // Such a call is correct outside the definition of f, but not in its body
    CoreExpressionChecker checker = new CoreExpressionChecker(new HashSet<>(), DummyEquations.getInstance(), null);
    lam.accept(checker, null);
    checker.setInvariantParameters(Collections.singleton(x));
    assertThrows(CoreException.class, () -> lam.accept(checker, null));
  }

  @Test
  public void errorsAreReportedInOrder() {
    typeCheckModule("""
      \\func f1 : Nat => 1
      \\func f2 : Nat => 2
      \\func f3 : Nat => 3
      \\func f4 : Nat => 4
      """);
    List<TCDefReferable> definitions = getDefinitions();
    List<TCDefReferable> wrong = new ArrayList<>();
    for (TCDefReferable ref : definitions) {
      if (ref.getTypechecked() instanceof FunctionDefinition function) {
        function.setResultType(new UniverseExpression(Sort.SET0));
        wrong.add(ref);
      }
    }
    assertEquals(4, wrong.size());

    List<GeneralError> errors = new ArrayList<>();
    try (ParallelCoreChecker checker = new ParallelCoreChecker(4, ProgressReporter.empty())) {
      assertFalse(checker.submit(definitions).await(new ListErrorReporter(errors)));
    }
    List<Object> reported = new ArrayList<>();
    for (GeneralError error : errors) {
      reported.add(((LocalError) error).definition);
    }
    assertEquals(wrong, reported);
  }

  @Test
  public void exceptionsAreRethrown() {
    typeCheckModule("\\func f : Nat => 1");
    ((FunctionDefinition) getDefinition("f")).setResultType(null);
    try (ParallelCoreChecker checker = new ParallelCoreChecker(2, ProgressReporter.empty())) {
      ParallelCoreChecker.Batch batch = checker.submit(Collections.singletonList(get("f")));
      assertThrows(NullPointerException.class, () -> batch.await(new ListErrorReporter(new ArrayList<>())));
    }
  }
}
