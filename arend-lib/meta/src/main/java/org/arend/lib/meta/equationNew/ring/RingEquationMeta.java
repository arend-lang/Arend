package org.arend.lib.meta.equationNew.ring;

import org.arend.ext.core.definition.CoreClassDefinition;
import org.arend.ext.reference.ArendRef;
import org.arend.ext.typechecking.meta.Dependency;
import org.jetbrains.annotations.NotNull;

public class RingEquationMeta extends BaseUnitalRingEquationMeta {
  @Dependency CoreClassDefinition Ring;
  @Dependency ArendRef RingSolverModel;
  @Dependency(name = "RingSolverModel.terms-equality")      ArendRef termsEquality;
  @Dependency(name = "RingSolverModel.terms-equality-conv") ArendRef termsEqualityConv;
  @Dependency(name = "RingSolverModel.apply-axioms")        ArendRef applyAxioms;

  @Override
  protected boolean isCommutative() {
    return false;
  }

  @Override
  protected @NotNull CoreClassDefinition getClassDef() {
    return Ring;
  }

  @Override
  protected @NotNull ArendRef getSolverModel() {
    return RingSolverModel;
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
