package org.arend.lib.meta.equationNew.ring;

import org.arend.ext.core.definition.CoreClassDefinition;
import org.arend.ext.reference.ArendRef;
import org.arend.ext.typechecking.meta.Dependency;
import org.jetbrains.annotations.NotNull;

public class PseudoCRingEquationMeta extends BasePseudoRingEquationMeta {
  @Dependency CoreClassDefinition PseudoCRing;
  @Dependency ArendRef PseudoCRingSolverModel;
  @Dependency(name = "PseudoCRingSolverModel.terms-equality")      ArendRef termsEquality;
  @Dependency(name = "PseudoCRingSolverModel.terms-equality-conv") ArendRef termsEqualityConv;
  @Dependency(name = "PseudoCRingSolverModel.apply-axioms")        ArendRef applyAxioms;

  @Override
  protected boolean isCommutative() {
    return true;
  }

  @Override
  protected @NotNull CoreClassDefinition getClassDef() {
    return PseudoCRing;
  }

  @Override
  protected @NotNull ArendRef getSolverModel() {
    return PseudoCRingSolverModel;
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
