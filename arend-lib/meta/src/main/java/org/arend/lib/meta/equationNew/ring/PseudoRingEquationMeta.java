package org.arend.lib.meta.equationNew.ring;

import org.arend.ext.core.definition.CoreClassDefinition;
import org.arend.ext.reference.ArendRef;
import org.arend.ext.typechecking.meta.Dependency;
import org.jetbrains.annotations.NotNull;

public class PseudoRingEquationMeta extends BasePseudoRingEquationMeta {
  @Dependency CoreClassDefinition PseudoRing;
  @Dependency ArendRef PseudoRingSolverModel;
  @Dependency(name = "PseudoRingSolverModel.terms-equality")      ArendRef termsEquality;
  @Dependency(name = "PseudoRingSolverModel.terms-equality-conv") ArendRef termsEqualityConv;
  @Dependency(name = "PseudoRingSolverModel.apply-axioms")        ArendRef applyAxioms;

  @Override
  protected boolean isCommutative() {
    return false;
  }

  @Override
  protected @NotNull CoreClassDefinition getClassDef() {
    return PseudoRing;
  }

  @Override
  protected @NotNull ArendRef getSolverModel() {
    return PseudoRingSolverModel;
  }

  @Override
  protected @NotNull ArendRef getTermsEquality() {
    return termsEquality;
  }

  @Override
  protected @NotNull ArendRef getTermsEqualityConv() {
    return termsEqualityConv;
  }

  @Override
  protected @NotNull ArendRef getApplyAxioms() {
    return applyAxioms;
  }
}
