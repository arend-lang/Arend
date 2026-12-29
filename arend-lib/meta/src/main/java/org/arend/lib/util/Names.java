package org.arend.lib.util;

import org.arend.ext.core.definition.CoreClassDefinition;
import org.arend.ext.core.definition.CoreClassField;
import org.arend.ext.core.expr.CoreClassCallExpression;
import org.arend.ext.core.expr.CoreExpression;
import org.arend.ext.module.FullName;
import org.arend.ext.module.LongName;
import org.arend.ext.module.ModuleLocation;
import org.arend.ext.module.ModulePath;

public class Names {
  private static final String LIBRARY_NAME = "arend-lib";
  public static final FullName EMPTY = fullName(getLogicModule(), new LongName("Empty"));
  public static final FullName APPEND = fullName(getListModule(), new LongName("++"));
  public static final FullName CONS = fullName(getListModule(), new LongName("List", "::"));
  public static final FullName NIL = fullName(getListModule(), new LongName("List", "nil"));
  public static final FullName STRING = fullName(getStringModule(), new LongName("String"));
  public static final FullName BASE_SET = fullName(getSetModule(), new LongName("BaseSet"));
  public static final FullName CARRIER = fullName(getSetModule(), new LongName("BaseSet", "E"));
  public static final FullName ZRO = fullName(getPointedModule(), new LongName("AddPointed", "zro"));
  public static final FullName IDE = fullName(getPointedModule(), new LongName("Pointed", "ide"));
  public static final FullName NEGATIVE = fullName(getGroupModule(), new LongName("AddGroup", "negative"));
  public static final FullName NAT_COEF = fullName(getSemiringModule(), new LongName("Semiring", "natCoef"));
  public static final FullName IS_EQUIV = fullName(getEquivModule(), new LongName("IsEquiv"));
  public static final FullName SET_HOM = fullName(getSetHomModule(), new LongName("SetHom"));
  public static final FullName CAT_MAP = fullName(getCategoryModule(), new LongName("Map"));
  public static final FullName PRECAT = fullName(getCategoryModule(), new LongName("Precat"));
  public static final FullName LINEAR_ORDER = fullName(getLinearOrderModule(), new LongName("LinearOrder"));
  public static final FullName LESS = fullName(getStrictOrderModule(), new LongName("StrictPoset", "<"));
  public static final FullName ORDERED_ASSOC_ALGEBRA = fullName(getOrderedModule(), new LongName("OrderedAAlgebra"));
  public static final FullName LEFT_MODULE = fullName(getModuleModule(), new LongName("LModule"));
  public static final FullName INT_RING = fullName(getIntModule(), new LongName("IntRing"));
  public static final FullName NAT_SEMIRING = fullName(getNatModule(), new LongName("NatSemiring"));
  public static final FullName RAT_FIELD = fullName(getRatModule(), new LongName("RatField"));

  private static FullName fullName(ModulePath modulePath, LongName longName) {
    return new FullName(new ModuleLocation(LIBRARY_NAME, ModuleLocation.LocationKind.SOURCE, modulePath), longName);
  }

  public static CoreClassDefinition findBaseSetSuperClass(CoreClassDefinition definition) {
    return definition.findAncestor(superClass -> superClass.getSuperClasses().isEmpty() && superClass.getRef().checkName(BASE_SET));
  }

  public static boolean isSetHierarchy(CoreClassDefinition definition) {
    return findBaseSetSuperClass(definition) != null;
  }

  public static CoreClassDefinition findSuperClass(CoreClassDefinition definition, FullName fullName) {
    return definition.findAncestor(superClass -> superClass.getRef().checkName(fullName));
  }

  public static boolean isSubClass(CoreClassDefinition definition, FullName fullName) {
    return findSuperClass(definition, fullName) != null;
  }

  public static CoreClassField findSuperField(CoreClassDefinition definition, FullName superClassName, String fieldName) {
    CoreClassDefinition superClass = findSuperClass(definition, superClassName);
    return superClass == null ? null : superClass.findField(fieldName);
  }

  public static CoreExpression getClosedImplementation(CoreClassCallExpression classCall, FullName superClassName, String fieldName) {
    CoreClassField field = findSuperField(classCall.getDefinition(), superClassName, fieldName);
    return field == null ? null : classCall.getClosedImplementation(field);
  }

  public static CoreExpression getAbsImplementation(CoreClassCallExpression classCall, FullName superClassName, String fieldName) {
    CoreClassField field = findSuperField(classCall.getDefinition(), superClassName, fieldName);
    return field == null ? null : classCall.getAbsImplementationHere(field);
  }

  // Constructors and fields

  public static String getNil() {
    return "nil";
  }

  public static String getSetHomFunc() {
    return "func";
  }

  public static String getHom() {
    return "Hom";
  }

  public static String getOb() {
    return "Ob";
  }

  public static String getId() {
    return "id";
  }

  public static String getMapCat() {
    return "C";
  }

  public static String getModuleRing() {
    return "R";
  }

  // Modules

  public static ModulePath getAlgebraModule() {
    return new ModulePath("Algebra", "Algebra");
  }

  public static ModulePath getGroupModule() {
    return new ModulePath("Algebra", "Group");
  }

  public static ModulePath getGroupSolverModule() {
    return new ModulePath("Algebra", "Group", "Solver");
  }

  public static ModulePath getLinearSolverModule() {
    return new ModulePath("Algebra", "Linear", "Solver");
  }

  public static ModulePath getModuleModule() {
    return new ModulePath("Algebra", "Module");
  }

  public static ModulePath getMonoidModule() {
    return new ModulePath("Algebra", "Monoid");
  }

  public static ModulePath getMonoidSolverModule() {
    return new ModulePath("Algebra", "Monoid", "Solver");
  }

  public static ModulePath getOrderedModule() {
    return new ModulePath("Algebra", "StrictlyOrdered");
  }

  public static ModulePath getPointedModule() {
    return new ModulePath("Algebra", "Pointed");
  }

  public static ModulePath getRingModule() {
    return new ModulePath("Algebra", "Ring");
  }

  public static ModulePath getRingSolverModule() {
    return new ModulePath("Algebra", "Ring", "Solver");
  }

  public static ModulePath getSemiringModule() {
    return new ModulePath("Algebra", "Semiring");
  }

  public static ModulePath getSolverModule() {
    return new ModulePath("Algebra", "Solver");
  }

  public static ModulePath getCommGroupSolverModule() {
    return new ModulePath("Algebra", "Solver", "CGroup");
  }

  public static ModulePath getCommMonoidSolverModule() {
    return new ModulePath("Algebra", "Solver", "CMonoid");
  }

  public static ModulePath getCommRingSolverModule() {
    return new ModulePath("Algebra", "Solver", "CRing");
  }

  public static ModulePath getCommSemiringSolverModule() {
    return new ModulePath("Algebra", "Solver", "CSemiring");
  }

  public static ModulePath getNewGroupSolverModule() {
    return new ModulePath("Algebra", "Solver", "Group");
  }

  public static ModulePath getNewMonoidSolverModule() {
    return new ModulePath("Algebra", "Solver", "Monoid");
  }

  public static ModulePath getNewRingSolverModule() {
    return new ModulePath("Algebra", "Solver", "Ring");
  }

  public static ModulePath getFieldModule() {
    return new ModulePath("Algebra", "Field");
  }

  public static ModulePath getFieldSolverModule() {
    return new ModulePath("Algebra", "Solver", "Field");
  }

  public static ModulePath getFieldNormalSolverModule() {
    return new ModulePath("Algebra", "Solver", "Field", "Normal");
  }

  public static ModulePath getNewSemiringSolverModule() {
    return new ModulePath("Algebra", "Solver", "Semiring");
  }

  public static ModulePath getSemigroupSolverModule() {
    return new ModulePath("Algebra", "Solver", "Semigroup");
  }

  public static ModulePath getCSemigroupSolverModule() {
    return new ModulePath("Algebra", "Solver", "CSemigroup");
  }

  public static ModulePath getBooleanRingModule() {
    return new ModulePath("Algebra", "Ring", "Boolean");
  }

  public static ModulePath getPseudoRingSolverModule() {
    return new ModulePath("Algebra", "Solver", "PseudoRing");
  }

  public static ModulePath getPseudoCRingSolverModule() {
    return new ModulePath("Algebra", "Solver", "PseudoCRing");
  }

  public static ModulePath getBooleanRingSolverModule() {
    return new ModulePath("Algebra", "Solver", "BooleanRing");
  }

  public static ModulePath getIntModule() {
    return new ModulePath("Arith", "Int");
  }

  public static ModulePath getNatModule() {
    return new ModulePath("Arith", "Nat");
  }

  public static ModulePath getRatModule() {
    return new ModulePath("Arith", "Rat");
  }

  public static ModulePath getCategoryModule() {
    return new ModulePath("Category");
  }

  public static ModulePath getCategorySolverModule() {
    return new ModulePath("Category", "Solver");
  }

  public static ModulePath getBoolModule() {
    return new ModulePath("Data", "Bool");
  }

  public static ModulePath getListModule() {
    return new ModulePath("Data", "List");
  }

  public static ModulePath getStringModule() {
    return new ModulePath("Data", "String");
  }

  public static ModulePath getEquivModule() {
    return new ModulePath("Equiv");
  }

  public static ModulePath getUnivalenceModule() {
    return new ModulePath("Equiv", "Univalence");
  }

  public static ModulePath getLogicModule() {
    return new ModulePath("Logic");
  }

  public static ModulePath getLatticeModule() {
    return new ModulePath("Order", "Lattice");
  }

  public static ModulePath getBiorderedModule() {
    return new ModulePath("Order", "Biordered");
  }

  public static ModulePath getLinearOrderModule() {
    return new ModulePath("Order", "LinearOrder");
  }

  public static ModulePath getPartialOrderModule() {
    return new ModulePath("Order", "PartialOrder");
  }

  public static ModulePath getStrictOrderModule() {
    return new ModulePath("Order", "StrictOrder");
  }

  public static ModulePath getPathsModule() {
    return new ModulePath("Paths");
  }

  public static ModulePath getSetModule() {
    return new ModulePath("Set");
  }

  public static ModulePath getSetCategoryModule() {
    return new ModulePath("Set", "SetCategory");
  }

  public static ModulePath getSetHomModule() {
    return new ModulePath("Set", "SetHom");
  }
}
