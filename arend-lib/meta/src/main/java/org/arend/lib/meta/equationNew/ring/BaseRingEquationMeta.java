package org.arend.lib.meta.equationNew.ring;

import org.arend.ext.concrete.ConcreteFactory;
import org.arend.ext.concrete.expr.ConcreteExpression;
import org.arend.ext.core.definition.CoreClassField;
import org.arend.ext.core.expr.CoreExpression;
import org.arend.ext.reference.ArendRef;
import org.arend.ext.typechecking.ExpressionTypechecker;
import org.arend.ext.typechecking.meta.Dependency;
import org.arend.ext.util.Pair;
import org.arend.lib.error.equation.EquationFindError;
import org.arend.lib.meta.equationNew.group.BaseCommutativeGroupEquationMeta;
import org.arend.lib.meta.equationNew.term.TermOperation;
import org.arend.lib.ring.Monomial;
import org.arend.lib.util.Lazy;
import org.arend.lib.util.Utils;
import org.arend.lib.util.Values;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public abstract class BaseRingEquationMeta extends BaseAlgebraEquationMeta {
  @Dependency(name = "AddGroup.negative") CoreClassField negative;

  protected abstract @NotNull ArendRef getTermsEquality();
  protected abstract @NotNull ArendRef getTermsEqualityConv();
  protected abstract @NotNull ArendRef getApplyAxioms();

  @Override
  protected @NotNull ConcreteExpression getTermsEquality(@NotNull Lazy<ArendRef> solverRef, @Nullable ConcreteExpression solver, @NotNull ConcreteFactory factory) {
    return factory.ref(getTermsEquality());
  }

  @Override
  protected @NotNull ConcreteExpression getTermsEqualityConv(@NotNull Lazy<ArendRef> solverRef, @NotNull ConcreteFactory factory) {
    return factory.ref(getTermsEqualityConv());
  }

  @Override
  protected @Nullable CoreClassField getNegative() {
    return negative;
  }

  @Override
  protected @Nullable BaseCommutativeGroupEquationMeta.MyHint<List<Monomial>> parseHint(@NotNull ConcreteExpression hint, @NotNull CoreExpression hintType, @NotNull List<TermOperation> operations, @NotNull Values<CoreExpression> values, @NotNull ExpressionTypechecker typechecker) {
    return BaseCommutativeGroupEquationMeta.parseCoefHint(hint, hintType, operations, values, typechecker, this);
  }

  protected Integer getHintCoefficient(Hint<List<Monomial>> hint) {
    return ((BaseCommutativeGroupEquationMeta.MyHint<List<Monomial>>) hint).coefficient;
  }

  protected static void addNF(List<Monomial> poly, int coef, List<Monomial> add) {
    for (Monomial monomial : add) {
      poly.add(monomial.multiply(coef));
    }
  }

  protected static ConcreteExpression getConcreteAxiom(ConcreteExpression factor, Hint<List<Monomial>> hint, ArendRef varTerm, ConcreteFactory factory) {
    return factory.tuple(
        factor,
        hint.left.generateReflectedTerm(factory, varTerm),
        hint.right.generateReflectedTerm(factory, varTerm),
        factory.core(hint.typed));
  }

  protected ConcreteExpression applyHint(Hint<List<Monomial>> hint, List<Monomial> newNF, ConcreteFactory factory) {
    int c = ((BaseCommutativeGroupEquationMeta.MyHint<List<Monomial>>) hint).getCoefficient();
    addNF(newNF, -c, hint.leftNF);
    addNF(newNF, c, hint.rightNF);
    return getConcreteAxiom(nfToConcrete(Collections.singletonList(new Monomial(BigInteger.valueOf(c), Collections.emptyList())), factory), hint, getVarTerm(), factory);
  }

  @Override
  protected @Nullable Pair<HintResult<List<Monomial>>, HintResult<List<Monomial>>> applyHints(@NotNull List<Hint<List<Monomial>>> hints, @NotNull List<Monomial> left, @NotNull List<Monomial> right, @NotNull Lazy<ArendRef> solverRef, @NotNull Lazy<ArendRef> envRef, @NotNull Values<CoreExpression> values, @NotNull ExpressionTypechecker typechecker, @NotNull ConcreteFactory factory) {
    List<Monomial> newNF = new ArrayList<>(left);
    addNF(newNF, -1, right);

    List<ConcreteExpression> axioms = new ArrayList<>();
    for (Hint<List<Monomial>> hint : hints) {
      if (isCommutative() && getHintCoefficient(hint) == null && !hint.leftNF.isEmpty()) {
        newNF = normalizeNF(newNF);
        var divRem = Monomial.divideAndRemainder(newNF, hint.leftNF);
        if (divRem.proj1.isEmpty()) {
          typechecker.getErrorReporter().report(new EquationFindError<>(getNFPrettyPrinter(), newNF, Collections.emptyList(), hint.leftNF, values.getValues(), hint.originalExpression));
          return null;
        }
        axioms.add(getConcreteAxiom(nfToConcrete(divRem.proj1, factory), hint, getVarTerm(), factory));
        newNF = new ArrayList<>();
        Monomial.multiplyComm(hint.rightNF, divRem.proj1, newNF);
        newNF.addAll(divRem.proj2);
      } else {
        axioms.add(applyHint(hint, newNF, factory));
      }
    }

    newNF = normalizeNF(newNF);
    return new Pair<>(new HintResult<>(factory.app(factory.ref(getApplyAxioms()), true, factory.ref(envRef.get()), Utils.makeArray(axioms, factory), nfToConcrete(newNF, factory)), newNF), new HintResult<>(null, Collections.emptyList()));
  }
}
