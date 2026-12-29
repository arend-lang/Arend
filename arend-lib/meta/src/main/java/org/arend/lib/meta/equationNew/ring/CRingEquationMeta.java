package org.arend.lib.meta.equationNew.ring;

import org.arend.ext.core.definition.CoreClassDefinition;
import org.arend.ext.reference.ArendRef;
import org.arend.ext.typechecking.meta.Dependency;
import org.jetbrains.annotations.NotNull;

public class CRingEquationMeta extends BaseUnitalRingEquationMeta {
  @Dependency CoreClassDefinition CRing;
  @Dependency ArendRef CRingSolverModel;
  @Dependency(name = "CRingSolverModel.terms-equality")      ArendRef termsEquality;
  @Dependency(name = "CRingSolverModel.terms-equality-conv") ArendRef termsEqualityConv;
  @Dependency(name = "CRingSolverModel.apply-axioms")        ArendRef applyAxioms;

  @Override
  protected boolean isCommutative() {
    return true;
  }

  @Override
  protected @NotNull CoreClassDefinition getClassDef() {
    return CRing;
  }

  @Override
  protected @NotNull ArendRef getSolverModel() {
    return CRingSolverModel;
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
