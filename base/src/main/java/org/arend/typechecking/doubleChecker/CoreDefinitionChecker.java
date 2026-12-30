package org.arend.typechecking.doubleChecker;

import org.arend.core.context.param.DependentLink;
import org.arend.core.context.param.SingleDependentLink;
import org.arend.core.context.param.TypedDependentLink;
import org.arend.core.definition.*;
import org.arend.core.elimtree.Body;
import org.arend.core.elimtree.ElimBody;
import org.arend.core.elimtree.IntervalElim;
import org.arend.core.expr.*;
import org.arend.core.expr.visitor.CompareVisitor;
import org.arend.core.sort.Level;
import org.arend.core.sort.Sort;
import org.arend.core.sort.SortExpression;
import org.arend.core.subst.ExprSubstitution;
import org.arend.core.subst.Levels;
import org.arend.ext.core.context.BindingVariance;
import org.arend.ext.core.definition.CoreFunctionDefinition;
import org.arend.ext.core.level.ConstLevel;
import org.arend.ext.core.ops.CMP;
import org.arend.ext.core.ops.NormalizationMode;
import org.arend.ext.error.ErrorReporter;
import org.arend.ext.error.TypeMismatchError;
import org.arend.ext.error.TypecheckingError;
import org.arend.ext.util.Pair;
import org.arend.ext.util.StringUtils;
import org.arend.prelude.Prelude;
import org.arend.typechecking.UseTypechecking;
import org.arend.typechecking.error.local.CoreErrorWrapper;
import org.arend.typechecking.implicitargs.equations.DummyEquations;
import org.arend.typechecking.patternmatching.PatternTypechecking;
import org.arend.typechecking.visitor.BaseDefinitionTypechecker;
import org.arend.typechecking.visitor.DefinitionTypechecker;

import java.math.BigInteger;
import java.util.*;

public class CoreDefinitionChecker extends BaseDefinitionTypechecker {
  private final CoreExpressionChecker myChecker;

  public CoreDefinitionChecker(ErrorReporter errorReporter) {
    super(errorReporter);
    myChecker = new CoreExpressionChecker(new HashSet<>(), DummyEquations.getInstance(), null);
  }

  void setErrorReporter(ErrorReporter errorReporter) {
    this.errorReporter = errorReporter;
  }

  public boolean check(Definition definition) {
    myChecker.clear();
    myChecker.setDefinition(definition);
    try {
      myChecker.checkDependentLink(definition.getParameters(), UniverseExpression.OMEGA, null, definition instanceof FunctionDefinition || definition instanceof DataDefinition, false);

      // TODO[double_check]: Check (mutual) recursion
      // TODO[double_check]: Check definition.hasUniverses()
      // TODO[double_check]: Check definition.getParametersLevels()

      if (definition instanceof FunctionDefinition) {
        return check((FunctionDefinition) definition);
      } else if (definition instanceof DataDefinition) {
        return check((DataDefinition) definition);
      } else if (definition instanceof ClassDefinition) {
        return check((ClassDefinition) definition);
      } else if (definition instanceof MetaTopDefinition) {
        return check((MetaTopDefinition) definition);
      } else {
        throw new IllegalStateException();
      }
    } catch (CoreException e) {
      errorReporter.report(e.error);
      return false;
    }
  }

  private BigInteger checkGroupoidalLevelProof(Expression proof, Expression type, List<DependentLink> categoricalParams) {
    Expression proofType = proof.accept(myChecker, null);
    Expression expectedType = DefinitionTypechecker.buildGroupoidalLevelProofType(type, categoricalParams);
    return CompareVisitor.compare(DummyEquations.getInstance(), CMP.EQ, proofType, expectedType, UniverseExpression.OMEGA, null) ? ConstLevel.PROP.value() : null;
  }

  private boolean check(FunctionDefinition definition) {
    Body body = definition.getReallyActualBody();
    boolean checkType = true;
    // If the classes are different, the body is complete and is checked against the result type as usual.
    if (body instanceof NewExpression newBody && newBody.getRenewExpression() == null && definition.getResultType() instanceof ClassCallExpression typeClassCall && newBody.getClassCall().getDefinition() == typeClassCall.getDefinition() && definition.getResultTypeLevel() == null) {
      Map<ClassField, Expression> newImpls = new LinkedHashMap<>();
      ClassCallExpression bodyClassCall = newBody.getClassCall();
      ClassCallExpression newClassCall = new ClassCallExpression(bodyClassCall.getDefinition(), typeClassCall.getLevels(), newImpls);
      Expression newThisBinding = new ReferenceExpression(newClassCall.getThisBinding());
      boolean ok = true;
      for (ClassField field : typeClassCall.getDefinition().getNotImplementedFields()) {
        Expression typeImpl = typeClassCall.getAbsImplementationHere(field);
        Expression bodyImpl = bodyClassCall.getAbsImplementationHere(field);
        if (typeImpl != null && bodyImpl != null) {
          ok = false;
          break;
        }
        if (typeImpl != null || bodyImpl != null) {
          newImpls.put(field, typeImpl != null ? typeImpl.subst(typeClassCall.getThisBinding(), newThisBinding) : bodyImpl.subst(bodyClassCall.getThisBinding(), newThisBinding));
        }
      }
      for (ClassField field : typeClassCall.getDefinition().getImplementedFields()) {
        Expression bodyImpl = bodyClassCall.getAbsImplementationHere(field);
        if (bodyImpl != null) {
          newImpls.put(field, bodyImpl.subst(bodyClassCall.getThisBinding(), newThisBinding));
        }
      }
      if (ok) {
        checkType = false;
        body = new NewExpression(null, newClassCall);
      }
    }

    Expression typeType = checkType ? (definition.getResultType() instanceof UniverseExpression && body instanceof Expression ? definition.getResultType() : myChecker.checkInf(definition.getResultType(), UniverseExpression.OMEGA, true)) : null;
    List<DependentLink> catParams = definition.getResultTypeLevel() == null ? Collections.emptyList() : DefinitionTypechecker.getCategoricalParameters(definition.getParameters());
    BigInteger catLevel = definition.getResultTypeLevel() == null ? null : checkGroupoidalLevelProof(definition.getResultTypeLevel(), definition.getResultType(), catParams);
    BigInteger level = catLevel != null ? catLevel : definition.getResultTypeLevel() == null ? null : myChecker.checkLevelProof(definition.getResultTypeLevel(), definition.getResultType());

    if (definition.getKind() == CoreFunctionDefinition.Kind.LEMMA && !Objects.equals(level, ConstLevel.PROP.value())) {
      if (!DefinitionTypechecker.isBoxed(definition)) {
        DefCallExpression resultDefCall = definition.getResultType().cast(DefCallExpression.class);
        if (resultDefCall == null || !Objects.equals(resultDefCall.getUseLevel(), ConstLevel.PROP.value())) {
          SortExpression sort = typeType == null ? definition.getResultType().getSortExpressionOfType() : typeType.toSortExpression();
          if (sort == null) {
            errorReporter.report(CoreErrorWrapper.make(new TypecheckingError("Cannot infer the sort of the type", null), definition.getResultType()));
            return false;
          }
          if (!sort.isProp()) {
            errorReporter.report(CoreErrorWrapper.make(new TypeMismatchError(new UniverseExpression(Sort.PROP), new UniverseExpression(sort), null), definition.getResultType()));
            return false;
          }
        }
      }
    }

    if (definition.isAxiom() && body == null) {
      return true;
    }

    if (catLevel == null) {
      return checkBody(definition, body, checkType, definition.getParameters(), definition.getResultType(), level);
    }

    // The proof shows that the function is covariant, so covariant parameters can be used as invariant ones in its body.
    myChecker.freeDependentLink(definition.getParameters());
    ExprSubstitution substitution = new ExprSubstitution();
    DependentLink parameters = makeInvariant(definition.getParameters(), substitution);
    myChecker.addDependentLink(parameters);
    myChecker.setInvariantParameters(new HashSet<>(catParams));
    // Clauses of other bodies do not refer to parameters of the definition
    return checkBody(definition, body instanceof Expression expr ? expr.subst(substitution) : body, checkType, parameters, definition.getResultType().subst(substitution), level);
  }

  /**
   * @return a copy of {@code parameters} in which all parameters are invariant.
   */
  private static DependentLink makeInvariant(DependentLink parameters, ExprSubstitution substitution) {
    DependentLink result = DependentLink.Helper.subst(parameters, substitution);
    for (DependentLink link = result; link.hasNext(); link = link.getNext()) {
      if (link instanceof TypedDependentLink typedLink) {
        typedLink.setVariance(BindingVariance.INVARIANT);
      }
    }
    return result;
  }

  private boolean checkBody(FunctionDefinition definition, Body body, boolean checkType, DependentLink parameters, Expression definitionType, BigInteger level) {
    if (body instanceof Expression) {
      Expression resultType = definitionType;
      if (resultType instanceof UniverseExpression universe && !(universe.getSortExpression() instanceof SortExpression.Const)) {
        for (DependentLink param = parameters; param.hasNext(); param = param.getNext()) {
          param = param.getNextTyped(null);
          if (param.getType().isInfinityLevel()) {
            resultType = UniverseExpression.OMEGA;
            break;
          }
        }
      }
      if (body instanceof CaseExpression) {
        myChecker.checkCase((CaseExpression) body, resultType, level);
      } else {
        ((Expression) body).accept(myChecker, checkType ? resultType : null);
      }
      return true;
    }

    ElimBody elimBody;
    if (body instanceof IntervalElim intervalElim) {
      if (intervalElim.getCases().isEmpty()) {
        errorReporter.report(new TypecheckingError("Empty IntervalElim", null));
        return false;
      }

      int offset = intervalElim.getOffset();
      DependentLink link = parameters;
      for (int i = 0; i < offset && link.hasNext(); i++) {
        link = link.getNext();
      }

      boolean someDIAndTotal = false;
      for (IntervalElim.CasePair casePair : intervalElim.getCases()) {
        if (!link.hasNext()) {
          errorReporter.report(new TypecheckingError("Interval elim has too many parameters", null));
          return false;
        }

        if (casePair.getLeftCase() == null && casePair.getRightCase() == null) {
          link = link.getNext();
          continue;
        }

        DataDefinition expectedType = casePair.isDirected() ? Prelude.DI : Prelude.INTERVAL;
        DataCallExpression dataCall = link.getType().normalize(NormalizationMode.WHNF).cast(DataCallExpression.class);
        if (dataCall == null || dataCall.getDefinition() != expectedType) {
          errorReporter.report(new TypeMismatchError(DataCallExpression.make(expectedType, Levels.EMPTY, Collections.emptyList()), link.getType(), null));
          return false;
        }
        if (expectedType == Prelude.DI && link.getVariance() == BindingVariance.INVARIANT && casePair.getLeftCase() != null && casePair.getRightCase() != null) {
          someDIAndTotal = true;
        }

        link = link.getNext();
      }

      // TODO[double_check]: Check interval conditions

      if (intervalElim.getOtherwise() == null && !someDIAndTotal) {
        errorReporter.report(new TypecheckingError("Missing non-interval clauses", null));
        return false;
      }

      elimBody = intervalElim.getOtherwise();
    } else if (body instanceof ElimBody) {
      elimBody = (ElimBody) body;
    } else if (body == null) {
      ClassCallExpression classCall = definitionType.normalize(NormalizationMode.WHNF).cast(ClassCallExpression.class);
      if (classCall == null) {
        errorReporter.report(new TypecheckingError("Missing a body", null));
        return false;
      }
      myChecker.checkCocoverage(classCall);
      return true;
    } else {
      throw new IllegalStateException();
    }

    if (elimBody != null) {
      myChecker.checkElimBody(definition, elimBody, parameters, definitionType, level, null, definition.isSFunc(), PatternTypechecking.Mode.FUNCTION);
    }
    return true;
  }

  private boolean check(DataDefinition definition) {
    myChecker.clear();

    if (definition.getParameters().hasNext()) {
      Set<DependentLink> parameters = new HashSet<>();
      for (DependentLink link = definition.getParameters(); link.hasNext(); link = link.getNext()) {
        parameters.add(link);
      }
      getCovariantParameters(definition, parameters);
      int index = 0;
      for (DependentLink link = definition.getParameters(); link.hasNext(); link = link.getNext()) {
        if (definition.isCovariant(index) && !parameters.contains(link)) {
          errorReporter.report(new TypecheckingError(StringUtils.ordinal(index) + " parameter is not covariant", null));
          return false;
        }
        index++;
      }
    }

    if (!definition.isTruncated() && definition.getSquasher() == null) {
      for (Constructor constructor : definition.getConstructors()) {
        if (constructor.getBody() instanceof IntervalElim && definition.getSortExpression().getSortHLevel() != null) {
          errorReporter.report(new TypecheckingError("A higher inductive type must have sort " + new Sort(Level.INFINITY, ConstLevel.INFINITY), null));
          return false;
        }
      }
    }

    for (Constructor constructor : definition.getConstructors()) {
      if (constructor.getDataType() != definition) {
        errorReporter.report(new TypecheckingError("Constructor '" + constructor.getName() + "' belongs to '" + definition.getName() + "', but its data type is '" + constructor.getDataType().getName() + "'", null));
        return false;
      }

      // TODO[double_check]: Check patterns

      myChecker.addDependentLink(constructor.getDataTypeParameters());
      SortExpression sort = myChecker.checkDependentLink(constructor.getParameters(), null);
      myChecker.freeDependentLink(constructor.getParameters());
      myChecker.freeDependentLink(constructor.getDataTypeParameters());

      /* TODO[double_check]: Check sort
      if (!checkDefinitionSort(definition.isTruncated() || definition.getSquasher() != null, constructor, sort, definition.getSortExpression())) {
        return false;
      }
      */

      // TODO[double_check]: Check clauses/body
    }

    return checkSquasher(definition.getSquasher(), definition, definition.getSortExpression().getSortHLevel());
  }

  private boolean check(MetaTopDefinition definition) {
    return true;
  }

  private boolean checkSquasher(FunctionDefinition squasher, Definition definition, BigInteger defLevel) {
    if (squasher == null) {
      return true;
    }

    ParametersLevel parametersLevel = UseTypechecking.typecheckLevel(null, squasher, definition, errorReporter);
    if (parametersLevel == null) {
      return false;
    }
    if (parametersLevel.parameters != null) {
      errorReporter.report(new TypecheckingError("\\use \\level " + squasher.getName() + " applies only to specific parameters", null));
      return false;
    }

    if (defLevel == null) {
      errorReporter.report(new TypecheckingError("Squashed definition does not have a fixed sort", null));
      return false;
    }

    if (parametersLevel.level == null || parametersLevel.level.compareTo(defLevel) > 0) {
      errorReporter.report(new TypecheckingError("The h-level " + defLevel + " of '" + definition.getName() + "' does not fit into the h-level " + new ConstLevel(parametersLevel.level) + " of \\use \\level " + squasher.getName(), null));
      return false;
    }

    return true;
  }

  private boolean checkDefinitionSort(boolean isSquashed, Definition definition, Sort defSort, Sort expectedSort) {
    boolean ok;
    if (isSquashed) {
      ok = expectedSort.isProp() || Level.compare(defSort.getPLevel(), expectedSort.getPLevel(), CMP.LE, DummyEquations.getInstance(), null);
    } else {
      ok = defSort.isLessOrEquals(expectedSort);
    }
    if (!ok) {
      errorReporter.report(new TypecheckingError("The sort " + defSort + " of '" + definition.getName() + "' does not fit into the expected sort " + expectedSort, null));
      return false;
    }
    return true;
  }

  private boolean visitClass(ClassDefinition classDef, Set<ClassDefinition> stack, Set<ClassDefinition> visited, Collection<ClassField> fields) {
    if (!visited.add(classDef)) {
      return true;
    }
    if (!stack.add(classDef)) {
      errorReporter.report(new TypecheckingError("Class '" + classDef.getName() + "' depends recursively on its super classes", null));
      return false;
    }

    for (ClassDefinition superClass : classDef.getSuperClasses()) {
      visitClass(superClass, stack, visited, fields);
    }

    fields.addAll(classDef.getPersonalFields());

    stack.remove(classDef);
    return true;
  }

  private boolean check(ClassDefinition definition) {
    Set<ClassField> fields = new HashSet<>();
    if (!visitClass(definition, new HashSet<>(), new HashSet<>(), fields)) {
      return false;
    }
    fields.removeAll(definition.getImplementedFields());
    if (!fields.equals(definition.getNotImplementedFields())) {
      errorReporter.report(new TypecheckingError("Class '" + definition.getName() + "' should have fields " + fields + ", but has fields " + definition.getNotImplementedFields(), null));
      return false;
    }
    for (Map.Entry<ClassField, Pair<AbsExpression, Boolean>> entry : definition.getDefaults()) {
      if (definition.isImplemented(entry.getKey())) {
        errorReporter.report(new TypecheckingError("Field '" + entry.getKey().getName() + "' is implemented and has a default implementation in class '" + definition.getName() + "'", null));
      }
    }

    for (Levels levels : definition.getSuperLevels().values()) {
      myChecker.checkLevels(levels, null);
    }

    for (ClassField field : definition.getPersonalFields()) {
      if (field.getParentClass() != definition) {
        errorReporter.report(new TypecheckingError("Field '" + field.getName() + "' belongs to '" + definition.getName() + "', but its class is '" + field.getParentClass().getName() + "'", null));
        return false;
      }

      PiExpression fieldType = definition.getFieldType(field);
      myChecker.addBinding(fieldType.getParameters(), fieldType.getCodomain());
      Expression typeType = myChecker.checkInf(fieldType.getCodomain(), UniverseExpression.OMEGA, true);
      myChecker.removeBinding(fieldType.getParameters());

      BigInteger level;
      if (field.getTypeLevel() != null) {
        List<DependentLink> parameters = new ArrayList<>();
        Expression type = fieldType;
        int sum = field.getNumberOfParameters();
        for (int i = 0; i < sum; ) {
          if (!(type instanceof PiExpression piType)) {
            errorReporter.report(new TypecheckingError("The type of field '" + field.getName() + "' should have at least " + sum + " parameters, but has only " + i, null));
            return false;
          }
          SingleDependentLink link = piType.getParameters();
          for (; link.hasNext() && i < sum; link = link.getNext(), i++) {
            parameters.add(link);
          }
          type = piType.getCodomain();
          if (link.hasNext()) {
            type = new PiExpression(link, type);
          }
        }

        for (DependentLink parameter : parameters) {
          myChecker.addBinding(parameter, null);
        }
        level = myChecker.checkLevelProof(field.getTypeLevel(), type);
        for (DependentLink parameter : parameters) {
          myChecker.removeBinding(parameter);
        }
      } else {
        level = null;
      }
      if (typeType == null) {
        return false;
      }

      SortExpression sort = typeType.toSortExpression();
      if (sort == null) {
        errorReporter.report(CoreErrorWrapper.make(new TypecheckingError("Cannot infer the sort of the type of field '" + field.getName() + "'", null), fieldType));
        return false;
      }

      /* TODO[double_check]: Check sort
      if (!definition.isImplemented(field) && !checkDefinitionSort(definition.getSquasher() != null, field, sort.withInfLevel(), definition.getSortExpression())) {
        return false;
      }
      */

      boolean propertyOK = !field.isProperty();
      if (level != null) {
        if (field.isProperty() && level.equals(ConstLevel.PROP.value())) {
          propertyOK = true;
        }
        if (!Objects.equals(field.getResultTypeLevel(), level)) {
          errorReporter.report(CoreErrorWrapper.make(new TypecheckingError("The level (" + new ConstLevel(field.getResultTypeLevel()) + ") of the type of the field does not match the level (" + level + ") inferred from the proof", null), fieldType));
        }
      }

      if (!propertyOK) {
        DefCallExpression defCall = fieldType.getCodomain().cast(DefCallExpression.class);
        if (defCall != null) {
          BigInteger defCallLevel = defCall.getUseLevel();
          propertyOK = defCallLevel != null && defCallLevel.equals(ConstLevel.PROP.value());
        }
      }

      if (!propertyOK && !sort.isProp()) {
        errorReporter.report(new TypecheckingError("The level of property '" + field.getName() + "' must be \\Prop", null));
        return false;
      }

      // TODO[double_check]: Check covariance
    }

    /* TODO[double_check]: Check sort
    if (!checkSquasher(definition.getSquasher(), definition, definition.getSortExpression())) {
      return false;
    }
    */

    // TODO[double_check]: Check occurrences of fields in other fields
    // TODO[double_check]: Check implemented
    // TODO[double_check]: Check overridden

    return true;
  }
}
