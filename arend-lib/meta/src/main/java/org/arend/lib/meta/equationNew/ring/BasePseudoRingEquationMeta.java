package org.arend.lib.meta.equationNew.ring;

import org.arend.ext.concrete.ConcreteFactory;
import org.arend.ext.concrete.expr.ConcreteExpression;
import org.arend.ext.core.expr.CoreExpression;
import org.arend.ext.reference.ArendRef;
import org.arend.ext.typechecking.TypedExpression;
import org.arend.ext.typechecking.meta.Dependency;
import org.arend.lib.error.equation.NFPrettyPrinter;
import org.arend.lib.error.equation.RingNFPrettyPrinter;
import org.arend.lib.meta.equationNew.monoid.NonCommutativeMonoidEquationMeta;
import org.arend.lib.ring.Monomial;
import org.arend.lib.util.Values;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.List;

/**
 * The base class for solvers for rings without a unit.
 * Since there are no numerals in such rings, the coefficients of normal forms are represented by {@code AddMonoid.*n}.
 */
public abstract class BasePseudoRingEquationMeta extends BaseRingEquationMeta {
  @Dependency(name = "AddMonoid.*n")                        ArendRef natMul;
  @Dependency(name = "PseudoRingSolverModel.Term.:zro")     ArendRef zroTerm;
  @Dependency(name = "PseudoRingSolverModel.Term.:_+")      ArendRef addTerm;
  @Dependency(name = "PseudoRingSolverModel.Term.:*")       ArendRef mulTerm;
  @Dependency(name = "PseudoRingSolverModel.Term.:negative") ArendRef negativeTerm;
  @Dependency(name = "PseudoRingSolverModel.Term.var")      ArendRef varTerm;

  @Override
  protected @NotNull ArendRef getZroTerm() {
    return zroTerm;
  }

  @Override
  protected @Nullable ArendRef getIdeTerm() {
    return null;
  }

  @Override
  protected @NotNull ArendRef getAddTerm() {
    return addTerm;
  }

  @Override
  protected @NotNull ArendRef getMulTerm() {
    return mulTerm;
  }

  @Override
  protected @Nullable ArendRef getCoefTerm() {
    return null;
  }

  @Override
  protected @Nullable ArendRef getNegativeTerm() {
    return negativeTerm;
  }

  @Override
  protected @NotNull ArendRef getVarTerm() {
    return varTerm;
  }

  @Override
  protected @NotNull NFPrettyPrinter<List<Monomial>> getNFPrettyPrinter() {
    return new RingNFPrettyPrinter(false);
  }

  @Override
  protected ConcreteExpression monomialToConcrete(Monomial monomial, Values<CoreExpression> values, TypedExpression instance, ConcreteFactory factory) {
    // Constant monomials do not occur since terms do not have constants except for zero
    if (monomial.elements().isEmpty()) throw new IllegalStateException();
    ConcreteExpression result = NonCommutativeMonoidEquationMeta.nfToConcreteTerm(monomial.elements(), values, instance, factory, ide.getRef(), mul.getRef());
    BigInteger pos = monomial.coefficient().abs();
    if (!pos.equals(BigInteger.ONE)) {
      result = factory.appBuilder(factory.ref(natMul)).app(factory.core(instance), false).app(factory.number(pos)).app(result).build();
    }
    return monomial.coefficient().signum() < 0 ? factory.app(factory.ref(negative.getRef()), true, result) : result;
  }
}
