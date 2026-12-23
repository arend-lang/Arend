package org.arend.typechecking.doubleChecker;

import org.arend.core.context.binding.*;
import org.arend.core.context.binding.inference.InferenceVariable;
import org.arend.core.context.param.*;
import org.arend.core.definition.*;
import org.arend.core.elimtree.ElimBody;
import org.arend.core.elimtree.ElimClause;
import org.arend.core.expr.*;
import org.arend.core.expr.let.HaveClause;
import org.arend.core.expr.visitor.*;
import org.arend.core.pattern.*;
import org.arend.core.sort.Level;
import org.arend.core.sort.Sort;
import org.arend.core.sort.SortExpression;
import org.arend.core.subst.ExprSubstitution;
import org.arend.core.subst.Levels;
import org.arend.ext.core.context.BindingVariance;
import org.arend.ext.core.level.ConstLevel;
import org.arend.ext.core.level.LevelSubstitution;
import org.arend.ext.core.ops.CMP;
import org.arend.ext.core.ops.NormalizationMode;
import org.arend.ext.error.*;
import org.arend.ext.prettyprinting.doc.DocFactory;
import org.arend.naming.reference.FieldReferable;
import org.arend.prelude.Prelude;
import org.arend.term.concrete.Concrete;
import org.arend.typechecking.error.local.*;
import org.arend.typechecking.implicitargs.equations.DummyEquations;
import org.arend.typechecking.implicitargs.equations.Equations;
import org.arend.typechecking.patternmatching.ConditionsChecking;
import org.arend.typechecking.patternmatching.ElimTypechecking;
import org.arend.typechecking.patternmatching.ExtElimClause;
import org.arend.typechecking.patternmatching.PatternTypechecking;
import org.arend.util.SingletonList;
import org.arend.util.SingletonMap;

import java.math.BigInteger;
import java.util.*;
import java.util.function.Function;

import static org.arend.core.expr.ExpressionFactory.*;

public class CoreExpressionChecker implements ExpressionVisitor<Expression, Expression> {
  private final CheckerContext myContext;
  private final Equations myEquations;
  private final Concrete.SourceNode mySourceNode;
  private List<? extends LevelVariable> myLevelParameters;
  private boolean myCheckLevelVariables;

  /**
   * Parameters of the current definition that are considered invariant even if they are declared as covariant.
   * This affects recursive calls: their arguments cannot depend on the categorical context.
   */
  private Set<DependentLink> myInvariantParameters = Collections.emptySet();

  /**
   * The types of the arguments of definition calls checked so far in the current definition.
   * They are reused when the sort of a call depends on the types of its arguments, so that these arguments are not typechecked again.
   */
  private Map<Expression, Expression> myArgumentTypes = new IdentityHashMap<>();

  /**
   * The sorts of the arguments of definition calls computed so far in the current definition.
   * The same argument often occurs in many calls, and its type must be normalized to compute the sort.
   */
  private Map<Expression, Map<SortExpression.Var, SortExpression>> myArgumentSorts = new IdentityHashMap<>();

  /** The expressions checked so far in the current definition. It is not used if the context is not tracked. */
  private final CheckedExpressions myCheckedExpressions = new CheckedExpressions();

  private final GetTypeVisitor myTypeVisitor = new GetTypeVisitor() {
    @Override
    public Expression getArgumentType(Expression argument) {
      Expression type = myArgumentTypes.get(argument);
      return type != null ? type : super.getArgumentType(argument);
    }

    @Override
    public SortExpression getArgumentSort(Expression argument, SortExpression.Var var) {
      Map<SortExpression.Var, SortExpression> sorts = myArgumentSorts.computeIfAbsent(argument, k -> new HashMap<>());
      SortExpression.Var key = new SortExpression.Var(0, var.fields(), var.hLevel());
      SortExpression sort = sorts.get(key);
      if (sort == null) {
        sort = super.getArgumentSort(argument, var);
        sorts.put(key, sort);
      }
      return sort;
    }
  };

  private static final String UNREPORTED_ERROR_MESSAGE = "an error expression that was not reported by the typechecker (this is a bug in the typechecker)";

  public CoreExpressionChecker(Set<Binding> context, Equations equations, Concrete.SourceNode sourceNode) {
    myContext = context == null ? null : new CheckerContext(context);
    myEquations = equations;
    mySourceNode = sourceNode;
  }

  void clear() {
    if (myContext != null) myContext.clear();
    myArgumentTypes = new IdentityHashMap<>(); // clearing takes time proportional to the capacity, which never decreases
    myArgumentSorts = new IdentityHashMap<>();
    myCheckedExpressions.clear();
    myLevelParameters = null;
    myCheckLevelVariables = false;
    myInvariantParameters = Collections.emptySet();
  }

  void setDefinition(Definition definition) {
    myLevelParameters = definition.getLevelParameters();
    myCheckLevelVariables = true;
  }

  void setInvariantParameters(Set<DependentLink> parameters) {
    myInvariantParameters = parameters;
    myCheckedExpressions.clear();
  }

  public Expression check(Expression expectedType, Expression actualType, Expression expression) {
    if (expectedType != null && !CompareVisitor.compare(myEquations, CMP.LE, actualType, expectedType, UniverseExpression.OMEGA, mySourceNode) && !checkClassCallEta(expectedType, actualType, expression)) {
      throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(expectedType, actualType, mySourceNode), expression));
    }
    return actualType;
  }

  /**
   * An instance {@code expression} of a class call also has the type in which every field is implemented by {@code expression.field} (eta for records).
   * The typechecker wraps such expressions in {@code \new} (see {@link org.arend.typechecking.visitor.CheckTypeVisitor#checkResult}),
   * but solutions of inference variables may be left unwrapped.
   */
  private boolean checkClassCallEta(Expression expectedType, Expression actualType, Expression expression) {
    if (expression == null) return false;
    ClassCallExpression expectedClassCall = expectedType.normalize(NormalizationMode.WHNF).cast(ClassCallExpression.class);
    if (expectedClassCall == null || expectedClassCall.getImplementedHere().isEmpty()) return false;
    ClassCallExpression actualClassCall = actualType.normalize(NormalizationMode.WHNF).cast(ClassCallExpression.class);
    if (actualClassCall == null || actualClassCall.getDefinition() == Prelude.DEP_ARRAY || !actualClassCall.getDefinition().isSubClassOf(expectedClassCall.getDefinition())) return false;
    ClassCallExpression etaType = new NewExpression(expression, new ClassCallExpression(actualClassCall.getDefinition(), actualClassCall.getLevels(), Collections.emptyMap())).getType();
    return CompareVisitor.compare(myEquations, CMP.LE, etaType, expectedClassCall, UniverseExpression.OMEGA, mySourceNode);
  }

  private void checkList(List<? extends Expression> args, DependentLink parameters, ExprSubstitution substitution, LevelSubstitution levelSubst, Expression owner) {
    checkList(args, parameters, substitution, levelSubst, false, owner);
  }

  /**
   * Checks arguments {@code args} of {@code owner} against {@code parameters}.
   * {@code owner} is used only as the context of errors caused by error expressions in the arguments.
   */
  private void checkList(List<? extends Expression> args, DependentLink parameters, ExprSubstitution substitution, LevelSubstitution levelSubst, boolean allowCatDomain, Expression owner) {
    for (Expression arg : args) {
      if (arg instanceof ErrorExpression errorExpr && errorExpr.isError()) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Argument '" + parameters.getName() + "'" + (owner instanceof DefCallExpression defCall ? " of '" + defCall.getDefinition().getName() + "'" : "") + " is " + UNREPORTED_ERROR_MESSAGE, mySourceNode), owner));
      }
      Expression expectedType = parameters.getType().subst(substitution, levelSubst);
      Expression argType;
      try {
        if (parameters.getVariance() == BindingVariance.INVARIANT || myInvariantParameters.contains(parameters)) {
          try (var ignored = clearCategoricalContext()) {
            argType = checkArgExpr(arg, expectedType, allowCatDomain);
          }
        } else {
          argType = checkArgExpr(arg, expectedType, allowCatDomain);
        }
      } catch (CoreException e) {
        // An error expression alone is a useless context; show the nearest enclosing term instead
        if (owner != null && e.error instanceof CoreErrorWrapper wrapper && wrapper.causeExpr instanceof ErrorExpression) {
          throw new CoreException(CoreErrorWrapper.make(wrapper.error, owner));
        }
        throw e;
      }
      if (argType != null) {
        myArgumentTypes.put(arg, argType);
      }
      substitution.add(parameters, arg);
      parameters = parameters.getNext();
    }
  }

  private Expression checkArgExpr(Expression arg, Expression expectedType, boolean allowInf) {
    if (allowInf && arg.getUnderlyingExpression() instanceof LamExpression lamExpr) {
      return checkLam(lamExpr, expectedType, null, true);
    }
    return arg.accept(this, expectedType);
  }

  /**
   * Checks an expression unless it was already checked in a context with the same variables.
   *
   * @param checker returns the type of the expression; it should not depend on the expected type.
   */
  private <T extends Expression> Expression checkOnce(T expr, Expression expectedType, Function<T, Expression> checker) {
    if (myContext == null) {
      return check(expectedType, checker.apply(expr), expr);
    }
    Expression type = myCheckedExpressions.getType(expr, myContext);
    if (type == null) {
      type = checker.apply(expr);
      myCheckedExpressions.add(expr, type);
    }
    return check(expectedType, type, expr);
  }

  void checkLevels(Levels levels, Expression expr) {
    for (Level level : levels.toList()) {
      checkLevel(level, expr);
    }
  }

  private void checkBoxes(DefCallExpression defCall) {
    DependentLink param = defCall.getDefinition().getParameters();
    for (Expression arg : defCall.getDefCallArguments()) {
      if (param.isProperty() && !arg.isInstance(BoxExpression.class)) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Parameter '" + param.getName() + "' must be boxed", mySourceNode), defCall));
      }
      param = param.getNext();
    }
  }

  @Override
  public Expression visitFunCall(FunCallExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkFunCall);
  }

  private Expression checkFunCall(FunCallExpression expr) {
    checkLevels(expr.getLevels(), expr);
    checkBoxes(expr);
    ExprSubstitution substitution = new ExprSubstitution();
    List<? extends Expression> args = expr.getDefCallArguments();
    checkList(args, expr.getDefinition().getParameters(), substitution, expr.getLevelSubstitution(), true, expr);
    Expression resultType = null;
    if (expr.getDefinition() == Prelude.MOD || expr.getDefinition() == Prelude.DIV_MOD) {
      Expression arg2 = args.get(1);
      IntegerExpression integer = arg2.cast(IntegerExpression.class);
      ConCallExpression conCall = arg2.cast(ConCallExpression.class);
      if (integer != null && !integer.isZero() || conCall != null && conCall.getDefinition() == Prelude.SUC) {
        resultType = expr.getDefinition() == Prelude.MOD ? ExpressionFactory.Fin(arg2) : ExpressionFactory.finDivModType(arg2);
      }
    }
    return resultType != null ? resultType : myTypeVisitor.visitFunCall(expr, null);
  }

  @Override
  public Expression visitConCall(ConCallExpression expr, Expression expectedType) {
    if (myContext == null) {
      return checkConCall(expr, expectedType);
    }
    Expression type = myCheckedExpressions.getType(expr, myContext);
    if (type != null) {
      return check(expectedType, type, expr);
    }
    type = checkConCall(expr, expectedType);
    myCheckedExpressions.add(expr, type);
    return type;
  }

  private Expression checkConCall(ConCallExpression expr, Expression expectedType) {
    checkLevels(expr.getLevels(), expr);
    checkBoxes(expr);
    if (expr.getDefinition() == Prelude.FIN_ZERO || expr.getDefinition() == Prelude.FIN_SUC) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("'Fin." + expr.getDefinition().getName() + "' is not allowed", mySourceNode), expr));
    }

    if (expr.getDefinition() == Prelude.SUC) {
      int sucs = 1;
      Expression expression = expr.getDefCallArguments().getFirst();
      while (expression instanceof ConCallExpression && ((ConCallExpression) expression).getDefinition() == Prelude.SUC) {
        sucs++;
        expression = ((ConCallExpression) expression).getDefCallArguments().getFirst();
      }
      DataCallExpression dataCall = expression.accept(this, null).normalize(NormalizationMode.WHNF).cast(DataCallExpression.class);
      if (dataCall != null && dataCall.getDefinition() == Prelude.FIN) {
        Expression arg = dataCall.getDefCallArguments().getFirst();
        for (int i = 0; i < sucs; i++) {
          arg = Suc(arg);
        }
        return check(expectedType, DataCallExpression.make(dataCall.getDefinition(), dataCall.getLevels(), new SingletonList<>(arg)), expr);
      }
      return check(expectedType, Nat(), expr);
    }

    Expression result = null;
    Expression it = expr;
    do {
      ConCallExpression conCall = (ConCallExpression) it;
      LevelSubstitution levelSubst = conCall.getLevelSubstitution();
      ExprSubstitution substitution = new ExprSubstitution();
      checkList(conCall.getDataTypeArguments(), conCall.getDefinition().getDataTypeParameters(), substitution, levelSubst, true, conCall);
      Expression actualType = conCall.getDefinition().getDataTypeExpression(conCall.getLevels(), conCall.getDataTypeArguments());
      check(expectedType, actualType, conCall);
      if (result == null) {
        result = actualType;
      }

      int recursiveParam = conCall.getDefinition().getRecursiveParameter();
      if (recursiveParam < 0) {
        checkList(conCall.getDefCallArguments(), conCall.getDefinition().getParameters(), substitution, levelSubst, true, conCall);
        return result;
      }

      DependentLink link = conCall.getDefinition().getParameters();
      for (int i = 0; i < conCall.getDefCallArguments().size(); i++) {
        if (i != recursiveParam) {
          Expression arg = conCall.getDefCallArguments().get(i);
          arg.accept(this, link.getType().subst(substitution, levelSubst));
          substitution.add(link, arg);
        } else {
          expectedType = link.getType().subst(substitution, levelSubst);
        }
        link = link.getNext();
      }

      it = conCall.getDefCallArguments().get(recursiveParam);
    } while (it instanceof ConCallExpression);

    it.accept(this, expectedType);
    return result;
  }

  @Override
  public Expression visitDataCall(DataCallExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkDataCall);
  }

  private Expression checkDataCall(DataCallExpression expr) {
    checkLevels(expr.getLevels(), expr);
    checkBoxes(expr);
    checkList(expr.getDefCallArguments(), expr.getDefinition().getParameters(), new ExprSubstitution(), expr.getLevelSubstitution(), true, expr);
    return myTypeVisitor.visitDataCall(expr, null);
  }

  @Override
  public Expression visitFieldCall(FieldCallExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkFieldCall);
  }

  private Expression checkFieldCall(FieldCallExpression expr) {
    Expression argType = expr.getArgument().accept(this, null).normalize(NormalizationMode.WHNF);
    ClassCallExpression argClassCall = argType.cast(ClassCallExpression.class);
    if (argClassCall == null || !argClassCall.getDefinition().isSubClassOf(expr.getDefinition().getParentClass())) {
      throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.refDoc(expr.getDefinition().getParentClass().getRef()), argType, mySourceNode), expr));
    }

    Expression actualType = null;
    Levels levels = argClassCall.getLevels();
    PiExpression overriddenType = argClassCall.getDefinition().getOverriddenType(expr.getDefinition(), levels);
    if (overriddenType != null) {
      actualType = overriddenType.applyExpression(expr.getArgument());
    }
    if (actualType == null) {
      actualType = expr.getDefinition().getResultType().subst(new ExprSubstitution(expr.getDefinition().getType().getParameters(), expr.getArgument()), argClassCall.getDefinition().castLevels(expr.getDefinition().getParentClass(), levels).makeSubstitution(expr.getDefinition()));
    }
    Level overrideLevel = argClassCall.getFieldLevelOverride(expr.getDefinition());
    if (overrideLevel != null) {
      Expression replaced = actualType.replaceInfinityLevel(overrideLevel);
      if (replaced != null) {
        actualType = replaced;
      }
    } else if (expr.getDefinition().isInfiniteField()) {
      // The type of an implemented infinite field is the type of its implementation
      Expression impl = argClassCall.getImplementation(expr.getDefinition(), expr.getArgument());
      if (impl != null) {
        Expression implType = impl.accept(myTypeVisitor, null);
        if (implType != null && !(implType instanceof ErrorExpression) && CompareVisitor.compare(myEquations, CMP.LE, implType, actualType, UniverseExpression.OMEGA, mySourceNode)) {
          actualType = implType;
        }
      }
    }
    return actualType;
  }

  @Override
  public Expression visitClassCall(ClassCallExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkClassCall);
  }

  private Expression checkClassCall(ClassCallExpression expr) {
    if (!(expr.getImplementedHere().size() <= 1 || expr.getImplementedHere() instanceof LinkedHashMap)) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Implementations in a classCall have wrong type: " + expr.getImplementedHere().getClass(), mySourceNode), expr));
    }
    checkLevels(expr.getLevels(), expr);
    addBinding(expr.getThisBinding(), expr);
    for (Map.Entry<ClassField, Expression> entry : expr.getImplementedHere().entrySet()) {
      Expression type = expr.getFieldType(entry.getKey());
      try (var ignored = clearCategoricalContext()) {
        if (entry.getKey().isProperty() || Objects.equals(entry.getKey().getResultTypeLevel(), ConstLevel.PROP.value())) {
          if (entry.getValue() instanceof LamExpression) {
            checkLam((LamExpression) entry.getValue(), type, ConstLevel.PROP.value());
          } else if (entry.getValue() instanceof CaseExpression) {
            checkCase((CaseExpression) entry.getValue(), type, ConstLevel.PROP.value());
          } else {
            entry.getValue().accept(this, type);
          }
        } else {
          entry.getValue().accept(this, type);
        }
      }
    }
    if (myContext != null) myContext.remove(expr.getThisBinding());

    return myTypeVisitor.visitClassCall(expr, null);
  }

  @Override
  public Expression visitApp(AppExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkApp);
  }

  private Expression checkApp(AppExpression expr) {
    Expression funType = expr.getFunction().accept(this, null).normalize(NormalizationMode.WHNF);
    PiExpression piType = funType.cast(PiExpression.class);
    if (piType == null) {
      throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.text("a pi type"), funType, mySourceNode), expr.getFunction()));
    }
    if (piType.getParameters().isExplicit() != expr.isExplicit()) {
      throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.text("a pi type with " + (expr.isExplicit() ? "explicit" : "implicit") + " parameter"), piType, mySourceNode), expr.getFunction()));
    }

    if (piType.getParameters().getVariance() == BindingVariance.INVARIANT) {
      try (var ignored = clearCategoricalContext()) {
        expr.getArgument().accept(this, piType.getParameters().getType());
      }
    } else {
      expr.getArgument().accept(this, piType.getParameters().getType());
    }
    return piType.applyExpression(expr.getArgument());
  }

  @Override
  public Expression visitReference(ReferenceExpression expr, Expression expectedType) {
    if (expr.getBinding() instanceof PersistentEvaluatingBinding) {
      return ((PersistentEvaluatingBinding) expr.getBinding()).getExpression().accept(this, expectedType);
    }
    if (myContext != null && !myContext.contains(expr.getBinding())) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Variable '" + expr.getBinding().getName() + "' is not bound", mySourceNode), expr));
    }
    return check(expectedType, expr.getBinding().getType(), expr);
  }

  @Override
  public Expression visitInferenceReference(InferenceReferenceExpression expr, Expression expectedType) {
    if (expr.getSubstExpression() != null) {
      return expr.getSubstExpression().accept(this, expectedType);
    }
    InferenceVariable infVar = expr.getVariable();
    for (Binding bound : infVar.getBounds()) {
      if (myContext != null && !myContext.contains(bound)) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Variable '" + bound.getName() + "' is not bound", mySourceNode), expr));
      }
    }
    return check(expectedType, infVar.getType(), expr);
  }

  @Override
  public Expression visitSubst(SubstExpression expr, Expression expectedType) {
    return expr.getSubstExpression().accept(this, expectedType);
  }

  void addBinding(Binding binding, Expression expr) {
    if (!binding.isUnused() && !(myContext == null || myContext.add(binding))) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Binding '" + binding.getName() + "' is already bound", mySourceNode), expr));
    }
  }

  void removeBinding(Binding binding) {
    if (myContext != null) myContext.remove(binding);
  }

  /** @return null if the context is not tracked; this is allowed in try-with-resources. */
  private CheckerContext.HiddenScope clearCategoricalContext() {
    return myContext == null ? null : myContext.hideVariantBindings();
  }

  private SortExpression toSort(Expression type) {
    SortExpression sort = type.toSortExpression();
    if (sort == null) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Cannot infer the sort of the type", mySourceNode), type));
    }
    return sort;
  }

  private List<SortExpression> checkDependentLinkWithResult(DependentLink link, Expression type, Expression expr, boolean isSigma, boolean allowCatDomain) {
    List<SortExpression> result = new ArrayList<>();
    DependentLink first = link;
    for (; link.hasNext(); link = link.getNext()) {
      addBinding(link, expr);
      if (link instanceof TypedDependentLink) {
        Expression paramType;
        boolean invariant = isSigma && link.getVariance() == BindingVariance.INVARIANT;
        // The type of a parameter of a covariant \Sigma-type may be released by previous parameters, so its sort is checked against the expected type later
        boolean released = isSigma && !invariant && link != first;
        Expression checkAgainst = invariant ? UniverseExpression.INF_OMEGA : released && type != UniverseExpression.INF_OMEGA ? null : type;
        if (isSigma && !invariant || allowCatDomain) {
          paramType = link.getType().accept(this, checkAgainst);
        } else {
          try (var ignored = clearCategoricalContext()) {
            paramType = link.getType().accept(this, checkAgainst);
          }
        }
        SortExpression sort = toSort(paramType);
        if (invariant) {
          sort = sort.withoutCat();
        } else if (released && sort.isInfinite()) {
          Expression releasedType = myTypeVisitor.getReleasedType(link.getType(), first, link);
          SortExpression releasedSort = releasedType == null ? null : releasedType.toSortExpression();
          if (releasedSort != null) {
            sort = releasedSort;
          }
        }
        result.add(sort);
        if (link.isProperty()) {
          if (!sort.isProp()) {
            throw new CoreException(CoreErrorWrapper.make(new LevelMismatchError(LevelMismatchError.TargetKind.SIGMA_FIELD, sort.withInfLevel(), mySourceNode), expr));
          }
        }
      }
    }
    return result;
  }

  Expression checkInf(Expression expr, Expression expectedType, boolean allowInf) {
    if (allowInf) {
      Expression underlyingExpr = expr.getUnderlyingExpression();
      if (underlyingExpr instanceof UniverseExpression universe) {
        return checkUniverse(universe, expectedType);
      } else if (underlyingExpr instanceof PiExpression piExpr) {
        return checkPi(piExpr, expectedType, true);
      }
    }
    return expr.accept(this, expectedType);
  }

  void checkDependentLink(DependentLink link, Expression type, Expression expr, boolean allowInf, boolean clearCatContext) {
    for (; link.hasNext(); link = link.getNext()) {
      addBinding(link, expr);
      if (link instanceof TypedDependentLink) {
        if (clearCatContext || link.getVariance() == BindingVariance.INVARIANT) {
          try (var ignored = clearCategoricalContext()) {
            checkInf(link.getType(), type, allowInf);
          }
        } else {
          checkInf(link.getType(), type, allowInf);
        }
      }
    }
  }

  SortExpression checkDependentLink(DependentLink link, Expression expr) {
    List<SortExpression> sorts = new ArrayList<>();
    for (; link.hasNext(); link = link.getNext()) {
      addBinding(link, expr);
      if (link instanceof TypedDependentLink) {
        SortExpression sort;
        if (link.getVariance() == BindingVariance.INVARIANT) {
          try (var ignored = clearCategoricalContext()) {
            sort = link.getType().accept(this, UniverseExpression.OMEGA).toSortExpression();
          }
        } else {
          sort = link.getType().accept(this, UniverseExpression.OMEGA).toSortExpression();
        }
        if (sort == null) {
          throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Cannot infer the sort of type", null), link.getType()));
        }
        sorts.add(sort);
      }
    }

    return SortExpression.makeMax(sorts);
  }

  void addDependentLink(DependentLink link) {
    for (; link.hasNext(); link = link.getNext()) {
      addBinding(link, null);
    }
  }

  void freeDependentLink(DependentLink link) {
    for (; link.hasNext(); link = link.getNext()) {
      if (myContext != null) myContext.remove(link);
    }
  }

  private Expression checkLam(LamExpression expr, Expression expectedType, BigInteger level) {
    return checkLam(expr, expectedType, level, false);
  }

  private Expression checkLam(LamExpression expr, Expression expectedType, BigInteger level, boolean allowCatDomain) {
    checkDependentLink(expr.getParameters(), UniverseExpression.OMEGA, expr, false, !allowCatDomain);
    Expression type;
    if (expr.getBody() instanceof LamExpression) {
      type = checkLam((LamExpression) expr.getBody(), null, level, allowCatDomain);
    } else if (expr.getBody() instanceof CaseExpression) {
      type = checkCase((CaseExpression) expr.getBody(), null, level);
    } else {
      type = expr.getBody().accept(this, null);
    }
    freeDependentLink(expr.getParameters());
    return check(expectedType, new PiExpression(expr.getParameters(), type), expr);
  }

  @Override
  public Expression visitLam(LamExpression expr, Expression expectedType) {
    return checkLam(expr, expectedType, null);
  }

  private Expression checkPi(PiExpression expr, Expression expectedType, boolean allowInf) {
    List<SortExpression> sort1 = checkDependentLinkWithResult(expr.getParameters(), null, expr, false, allowInf);
    SortExpression sort2 = toSort(checkInf(expr.getCodomain(), expectedType == UniverseExpression.INF_OMEGA ? expectedType : null, allowInf));
    if (sort2.isInfinite()) {
      Expression releasedType = myTypeVisitor.getReleasedType(expr.getCodomain(), Collections.singletonList(expr.getParameters()));
      SortExpression releasedSort = releasedType == null ? null : releasedType.toSortExpression();
      if (releasedSort != null) {
        sort2 = releasedSort;
      }
    }
    freeDependentLink(expr.getParameters());
    return check(expectedType, new UniverseExpression(SortExpression.makePi(SortExpression.makeMax(sort1), sort2)), expr);
  }

  @Override
  public Expression visitPi(PiExpression expr, Expression expectedType) {
    return checkPi(expr, expectedType, false);
  }

  @Override
  public Expression visitSigma(SigmaExpression expr, Expression expectedType) {
    for (DependentLink link = expr.getParameters(); link.hasNext(); link = link.getNext()) {
      if (link.getVariance() != expr.getVariance()) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("All parameters of a \\Sigma type must have the same variance", mySourceNode), expr));
      }
    }
    List<SortExpression> sorts = checkDependentLinkWithResult(expr.getParameters(), expectedType, expr, true, false);
    freeDependentLink(expr.getParameters());
    return check(expectedType, new UniverseExpression(SortExpression.makeMax(sorts)), expr);
  }

  private void checkLevel(Level level, Expression expr) {
    for (LevelVariable var : level.getVars()) {
      if (!myCheckLevelVariables) continue;
      List<? extends LevelVariable> params = myLevelParameters;
      if (params != null && params.isEmpty() || var instanceof ParamLevelVariable && (params == null || !params.contains(var))) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Variable '" + var + "' is not defined", mySourceNode), expr));
      }
    }
  }

  private Expression checkUniverse(UniverseExpression expr, Expression expectedType) {
    return check(expectedType, new UniverseExpression(SortExpression.makeSucc(expr.getSortExpression())), expr);
  }

  @Override
  public Expression visitUniverse(UniverseExpression expr, Expression expectedType) {
    if (expectedType != UniverseExpression.INF_OMEGA && expr.isInfinityLevel()) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Universes of the infinite level are not allowed", mySourceNode), expr));
    }
    return checkUniverse(expr, expectedType);
  }

  @Override
  public Expression visitError(ErrorExpression expr, Expression expectedType) {
    if (expr.isError()) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("The term contains " + UNREPORTED_ERROR_MESSAGE, mySourceNode), expr));
    }
    return expr.getExpression() == null ? expr : expr.replaceExpression(null);
  }

  @Override
  public Expression visitTuple(TupleExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkTuple);
  }

  private Expression checkTuple(TupleExpression expr) {
    visitSigma(expr.getSigmaType(), null);
    checkList(expr.getFields(), expr.getSigmaType().getParameters(), new ExprSubstitution(), LevelSubstitution.EMPTY, false, expr);
    return expr.getSigmaType();
  }

  @Override
  public Expression visitProj(ProjExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkProj);
  }

  private Expression checkProj(ProjExpression expr) {
    Expression type = expr.getExpression().accept(this, null).normalize(NormalizationMode.WHNF);
    SigmaExpression sigmaExpr = type.cast(SigmaExpression.class);
    if (sigmaExpr == null) {
      throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.text("a sigma type"), type, mySourceNode), expr.getExpression()));
    }

    ExprSubstitution substitution = new ExprSubstitution();
    DependentLink param = sigmaExpr.getParameters();
    for (int i = 0; true; i++) {
      if (!param.hasNext()) {
        throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.text("a sigma type with " + (expr.getField() + 1) + " parameter" + (expr.getField() == 0 ? "" : "s")), sigmaExpr, mySourceNode), expr.getExpression()));
      }
      if (i == expr.getField()) {
        break;
      }
      substitution.add(param, ProjExpression.make(expr.getExpression(), i, param.isProperty()));
      param = param.getNext();
    }

    return param.getType().subst(substitution);
  }

  void checkCocoverage(ClassCallExpression classCall) {
    if (classCall.getDefinition().getNumberOfNotImplementedFields() == classCall.getImplementedHere().size()) {
      return;
    }

    List<FieldReferable> fields = new ArrayList<>();
    for (ClassField field : classCall.getDefinition().getNotImplementedFields()) {
      if (!classCall.isImplementedHere(field)) {
        fields.add(field.getReferable());
      }
    }
    if (!fields.isEmpty()) {
      throw new CoreException(CoreErrorWrapper.make(new FieldsImplementationError(false, classCall.getDefinition().getReferable(), fields, mySourceNode), classCall));
    }
  }

  @Override
  public Expression visitNew(NewExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkNew);
  }

  private Expression checkNew(NewExpression expr) {
    ClassCallExpression classCall = expr.getType();
    visitClassCall(classCall, null);
    checkCocoverage(classCall);
    return classCall;
  }

  @Override
  public Expression visitPEval(PEvalExpression expr, Expression expectedType) {
    List<Expression> args = new ArrayList<>(3);
    args.add(expr.getExpression().accept(this, null));
    args.add(expr.getExpression());
    Expression evaluated = expr.eval();
    if (evaluated == null) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Expression does not evaluate", mySourceNode), expr.getExpression()));
    }

    args.add(evaluated);
    return check(expectedType, FunCallExpression.make(Prelude.PATH_INFIX, Levels.EMPTY, args), expr);
  }

  @Override
  public Expression visitBox(BoxExpression expr, Expression expectedType) {
    Expression type = expr.getType().accept(this, UniverseExpression.OMEGA);
    Sort sort = type.toSort();
    if (sort == null || !sort.isProp()) {
      throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError("The type of a boxed expression doe not live in \\Prop", new UniverseExpression(Sort.PROP), type.getType(), mySourceNode), expr));
    }
    return check(expectedType, expr.getType(), expr);
  }

  @Override
  public Expression visitLet(LetExpression expr, Expression expectedType) {
    for (HaveClause clause : expr.getClauses()) {
      if (clause.getVariance() == BindingVariance.INVARIANT) {
        try (var ignored = clearCategoricalContext()) {
          clause.getExpression().accept(this, null);
        }
      } else {
        clause.getExpression().accept(this, null);
      }
      addBinding(clause, expr);
    }
    Expression type = expr.getExpression().accept(this, expectedType);
    if (myContext != null) expr.getClauses().forEach(myContext::remove);
    return type;
  }

  BigInteger checkLevelProof(Expression proof, Expression type) {
    Expression proofType = proof.accept(this, null);

    List<SingleDependentLink> params = new ArrayList<>();
    PathTypeExpression codomain = proofType.getPiParameters(params, false).normalize(NormalizationMode.WHNF).cast(PathTypeExpression.class);
    if (codomain == null || codomain.isDirected() || codomain.getArgumentType().removeConstLam() == null || params.isEmpty() || params.size() % 2 == 1) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("\\level has wrong format", mySourceNode), proof));
    }

    for (int i = 0; i < params.size(); i += 2) {
      if (!CompareVisitor.compare(myEquations, CMP.EQ, type, params.get(i).getType(), UniverseExpression.OMEGA, mySourceNode) || !CompareVisitor.compare(myEquations, CMP.EQ, type, params.get(i + 1).getType(), UniverseExpression.OMEGA, mySourceNode)) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("\\level has wrong format", mySourceNode), proof));
      }

      List<Expression> args = new ArrayList<>();
      args.add(type);
      args.add(new ReferenceExpression(params.get(i)));
      args.add(new ReferenceExpression(params.get(i + 1)));
      type = FunCallExpression.make(Prelude.PATH_INFIX, Levels.EMPTY, args);
    }

    return BigInteger.valueOf(params.size() / 2 - 2);
  }

  /**
   * @param noEmpty false if the pattern contains an absurd pattern
   * @param pattern the expression pattern corresponding to the checked pattern; null if it is not constructed because of an absurd pattern
   */
  private record PatternResult(boolean noEmpty, ExpressionPattern pattern, Expression expression) {}

  private static PatternResult makeResult(boolean noEmpty, ConstructorExpressionPattern pattern, List<Expression> subExprs) {
    return new PatternResult(noEmpty, pattern, subExprs.contains(null) ? null : pattern.toExpression(subExprs));
  }

  private PatternResult checkElimPattern(Expression type, Pattern pattern, BindingVariance variance, List<Binding> newBindings, ExprSubstitution idpSubst, ExprSubstitution patternSubst, ExprSubstitution reversePatternSubst, Expression errorExpr) {
    if (pattern instanceof BindingPattern bindingPattern) {
      Expression actualType = pattern.getFirstBinding().getType();
      if (pattern.getFirstBinding() instanceof TypedDependentLink) {
        // Pattern bindings come from parameters, so their types are checked as parameter types
        checkInf(actualType, type.isInfinityLevel() ? UniverseExpression.INF_OMEGA : UniverseExpression.OMEGA, true);
      }
      Binding newBinding = new TypedBinding(pattern.getFirstBinding().getName(), type);
      newBindings.add(newBinding);
      patternSubst.add(pattern.getFirstBinding(), new ReferenceExpression(newBinding));
      reversePatternSubst.add(newBinding, new ReferenceExpression(pattern.getFirstBinding()));
      addBinding(pattern.getFirstBinding(), errorExpr);
      return new PatternResult(true, bindingPattern, new ReferenceExpression(pattern.getFirstBinding()));
    }

    if (pattern instanceof ConstructorPattern && Prelude.isIdpFunction(pattern.getDefinition())) {
      boolean directed = pattern.getDefinition() == Prelude.IDD;
      PathTypeExpression pathType = type instanceof PathTypeExpression pt && pt.isDirected() == directed ? pt : null;
      Expression constType = pathType == null ? null : pathType.getArgumentType().removeConstLam();
      if (constType == null) {
        throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(type, DocFactory.text(directed ? "_ ~> _" : "_ = _"), mySourceNode), errorExpr));
      }
      if (directed) {
        Sort typeSort = constType.getSortOfType();
        if (typeSort == null || typeSort.getHLevel().isCat()) {
          throw new CoreException(CoreErrorWrapper.make(new IdpPatternError(null, IdpPatternError.notInType(), pathType, mySourceNode), errorExpr));
        }
      }
      ExpressionPattern exprPattern = pattern.toExpressionPattern(type);
      if (exprPattern == null) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Cannot convert pattern", mySourceNode), errorExpr));
      }
      Expression left = pathType.getLeftArgument().subst(patternSubst).normalize(NormalizationMode.WHNF).subst(patternSubst);
      Expression right = pathType.getRightArgument().subst(patternSubst).normalize(NormalizationMode.WHNF).subst(patternSubst);
      ReferenceExpression refExprLeft = left.cast(ReferenceExpression.class);
      ReferenceExpression refExprRight = right.cast(ReferenceExpression.class);
      Binding refLeft = refExprLeft == null ? null : refExprLeft.getBinding();
      Binding refRight = refExprRight == null ? null : refExprRight.getBinding();
      if (refLeft == null && refRight == null) {
        throw new CoreException(CoreErrorWrapper.make(new IdpPatternError(null, IdpPatternError.noVariable(), pathType, mySourceNode), errorExpr));
      }

      // The variable that is eliminated is chosen as in PatternTypechecking: the later one unless it does not fit
      Binding var = null;
      Binding otherVar = null;
      for (Binding binding : newBindings) {
        if (binding == refLeft || binding == refRight) {
          if (var != null) otherVar = var;
          var = binding;
        }
      }
      if (var == null) {
        throw new CoreException(CoreErrorWrapper.make(new IdpPatternError(null, IdpPatternError.noParameter(), pathType, mySourceNode), errorExpr));
      }

      boolean requireCovariant = variance == BindingVariance.COVARIANT;
      if (requireCovariant && getPatternBindingVariance(var, reversePatternSubst) != BindingVariance.COVARIANT) {
        if (otherVar != null && getPatternBindingVariance(otherVar, reversePatternSubst) == BindingVariance.COVARIANT) {
          var = otherVar;
          otherVar = null;
        } else {
          throw new CoreException(CoreErrorWrapper.make(new IdpPatternError(null, IdpPatternError.notCovariant(), pathType, mySourceNode), errorExpr));
        }
      }

      // Types of bindings are not updated after previous idp patterns, so they are compared only to choose between two variables.
      // The types of pattern bindings are checked in checkElimBody.
      if (otherVar != null && (!requireCovariant || getPatternBindingVariance(otherVar, reversePatternSubst) == BindingVariance.COVARIANT)) {
        Expression normType = constType.normalize(NormalizationMode.WHNF);
        if (!(normType instanceof BaseDataCallExpression) && !CompareVisitor.compare(DummyEquations.getInstance(), CMP.EQ, normType, var.getType(), UniverseExpression.OMEGA, mySourceNode) && CompareVisitor.compare(DummyEquations.getInstance(), CMP.EQ, normType, otherVar.getType(), UniverseExpression.OMEGA, mySourceNode)) {
          var = otherVar;
        }
      }

      Expression otherExpr = ElimBindingVisitor.elimBinding(var == refLeft ? right : left, var);
      if (otherExpr == null) {
        throw new CoreException(CoreErrorWrapper.make(new IdpPatternError(null, IdpPatternError.variable(var.getName()), pathType, mySourceNode), errorExpr));
      }

      Set<Binding> freeVars = FreeVariablesCollector.getFreeVariables(otherExpr);
      Binding banVar = null;
      for (int i = newBindings.size() - 1; i >= 0; i--) {
        Binding binding = newBindings.get(i);
        if (binding == var) {
          break;
        }
        if (freeVars.contains(binding)) {
          banVar = binding;
        }
        if (banVar != null && binding.getType().findBinding(var)) {
          throw new CoreException(CoreErrorWrapper.make(new IdpPatternError(null, IdpPatternError.subst(var.getName(), binding.getName(), banVar.getName()), null, mySourceNode), errorExpr));
        }
      }

      var = ((ReferenceExpression) reversePatternSubst.get(var)).getBinding();
      if (myContext != null) myContext.remove(var);
      idpSubst.add(var, otherExpr.subst(reversePatternSubst));
      return new PatternResult(true, exprPattern, exprPattern.toExpression());
    }

    if (pattern instanceof ConstructorPattern && pattern.getConstructor() == null) {
      List<ExpressionPattern> subPatterns = new ArrayList<>();
      List<Expression> subExprs = new ArrayList<>();
      boolean noEmpty;
      ConstructorExpressionPattern exprPattern;
      DependentLink subParams;
      if (type instanceof SigmaExpression sigma) {
        subParams = sigma.getParameters();
      } else if (type instanceof ClassCallExpression classCall) {
        subParams = classCall.getClassFieldParameters();
      } else {
        throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.text("a sigma type or a class call"), type, mySourceNode), errorExpr));
      }
      if (variance == BindingVariance.COVARIANT && subParams.hasNext() && subParams.getVariance() == BindingVariance.INVARIANT) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Pattern matching on an invariant " + (type instanceof SigmaExpression ? "\\Sigma type" : "record") + " is not allowed for covariant parameters", mySourceNode), errorExpr));
      }
      // Components of a matched invariant parameter are invariant as in PatternTypechecking
      noEmpty = checkElimPatterns(subParams, variance == BindingVariance.INVARIANT, pattern.getSubPatterns(), new ExprSubstitution(), newBindings, idpSubst, patternSubst, reversePatternSubst, errorExpr, subPatterns, subExprs);
      exprPattern = type instanceof SigmaExpression sigma ? new ConstructorExpressionPattern(sigma, subPatterns) : new ConstructorExpressionPattern((ClassCallExpression) type, subPatterns);
      return makeResult(noEmpty, exprPattern, subExprs);
    }

    if (pattern instanceof ConstructorPattern && pattern.getConstructor() instanceof DConstructor constructor) {
      if (constructor != Prelude.EMPTY_ARRAY && constructor != Prelude.ARRAY_CONS) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Expected either '" + Prelude.EMPTY_ARRAY.getName() + "' or '" + Prelude.ARRAY_CONS.getName() + "'", mySourceNode), errorExpr));
      }
      if (!(type instanceof ClassCallExpression classCall && classCall.getDefinition() == Prelude.DEP_ARRAY)) {
        throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(new ClassCallExpression(Prelude.DEP_ARRAY, Levels.EMPTY), type, mySourceNode), errorExpr));
      }
      Expression origLength = classCall.getAbsImplementationHere(Prelude.ARRAY_LENGTH);
      Expression length = origLength == null ? null : origLength.normalize(NormalizationMode.WHNF);
      if (length != null && !(length instanceof IntegerExpression || length instanceof ConCallExpression && ((ConCallExpression) length).getDefinition() == Prelude.SUC)) {
        throw new CoreException(CoreErrorWrapper.make(new ImpossibleEliminationError(classCall, mySourceNode), errorExpr));
      }
      Boolean isEmpty = length == null ? null : length instanceof IntegerExpression && ((IntegerExpression) length).isZero();
      if (isEmpty != null && isEmpty != (constructor == Prelude.EMPTY_ARRAY)) {
        throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.text(Prelude.DEP_ARRAY.getName() + " " + (isEmpty ? "0" : "(" + Prelude.SUC + " _)")), type, mySourceNode), errorExpr));
      }
      List<ExpressionPattern> subPatterns = new ArrayList<>();
      List<Expression> subExprs = new ArrayList<>();
      boolean noEmpty = checkElimPatterns(constructor.getArrayParameters(classCall), variance == BindingVariance.INVARIANT, pattern.getSubPatterns(), new ExprSubstitution(), newBindings, idpSubst, patternSubst, reversePatternSubst, errorExpr, subPatterns, subExprs);
      Expression length1 = length == null || constructor == Prelude.EMPTY_ARRAY ? null : length.pred();
      return makeResult(noEmpty, new ConstructorExpressionPattern(new FunCallExpression(constructor, classCall.getLevels(), length1, classCall.getAbsImplementationHere(Prelude.ARRAY_ELEMENTS_TYPE)), classCall.getThisBinding(), origLength, subPatterns), subExprs);
    }

    if (!(type instanceof BaseDataCallExpression dataCall)) {
      throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.text("a data type"), type, mySourceNode), errorExpr));
    }

    if (pattern instanceof EmptyPattern emptyPattern) {
      List<ConCallExpression> conCalls = dataCall.getMatchedConstructors();
      if (conCalls == null) {
        throw new CoreException(CoreErrorWrapper.make(new ImpossibleEliminationError(dataCall, mySourceNode, null, null, null, null, null), errorExpr));
      }
      if (!conCalls.isEmpty()) {
        throw new CoreException(CoreErrorWrapper.make(new DataTypeNotEmptyError(dataCall, DataTypeNotEmptyError.getConstructors(conCalls), mySourceNode), errorExpr));
      }
      return new PatternResult(false, emptyPattern, null);
    }

    assert pattern instanceof ConstructorPattern;
    var conPattern = (ConstructorPattern<?>) pattern;
    if (!(conPattern.getDefinition() instanceof Constructor)) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Expected a constructor", mySourceNode), errorExpr));
    }

    List<ConCallExpression> conCalls = new ArrayList<>(1);
    if (!dataCall.getMatchedConCall((Constructor) conPattern.getDefinition(), conCalls)) {
      throw new CoreException(CoreErrorWrapper.make(new ImpossibleEliminationError(dataCall, mySourceNode, null, null, null, null, null), errorExpr));
    }
    if (conCalls.isEmpty()) {
      throw new CoreException(CoreErrorWrapper.make(new DataTypeNotEmptyError(dataCall, DataTypeNotEmptyError.getConstructors(conCalls), mySourceNode), errorExpr));
    }

    ConCallExpression conCall = conCalls.getFirst();
    List<ExpressionPattern> subPatterns = new ArrayList<>();
    List<Expression> subExprs = new ArrayList<>();
    boolean noEmpty = checkElimPatterns(DependentLink.Helper.subst(conCall.getDefinition().getParameters(), new ExprSubstitution().add(conCall.getDefinition().getDataTypeParameters(), conCall.getDataTypeArguments())), variance == BindingVariance.INVARIANT, pattern.getSubPatterns(), new ExprSubstitution(), newBindings, idpSubst, patternSubst, reversePatternSubst, errorExpr, subPatterns, subExprs);
    return makeResult(noEmpty, new ConstructorExpressionPattern(new ConCallExpression(conCall.getDefinition(), conCall.getLevels(), conCall.getDataTypeArguments(), Collections.emptyList()), subPatterns), subExprs);
  }

  private static BindingVariance getPatternBindingVariance(Binding newBinding, ExprSubstitution reversePatternSubst) {
    Expression expr = reversePatternSubst.get(newBinding);
    return expr instanceof ReferenceExpression refExpr && refExpr.getBinding() instanceof DependentLink link ? link.getVariance() : BindingVariance.INVARIANT;
  }

  private boolean checkElimPatterns(DependentLink parameters, boolean forceInvariant, List<? extends Pattern> patterns, ExprSubstitution substitution, List<Binding> newBindings, ExprSubstitution idpSubst, ExprSubstitution patternSubst, ExprSubstitution reversePatternSubst, Expression errorExpr, List<ExpressionPattern> exprPatterns, List<Expression> exprs) {
    boolean noEmpty = true;
    for (Pattern pattern : patterns) {
      if (!parameters.hasNext()) {
        throw new CoreException(CoreErrorWrapper.make(new CertainTypecheckingError(CertainTypecheckingError.Kind.TOO_MANY_PATTERNS, mySourceNode), errorExpr));
      }
      Expression type = parameters.getType().subst(substitution);
      List<FunCallExpression> typeConstructorFunCalls = new ArrayList<>();
      if (pattern instanceof ConstructorPattern) {
        type = PatternTypechecking.unfoldType(type, typeConstructorFunCalls);
      } else {
        type = type.normalize(NormalizationMode.WHNF);
      }
      ExprSubstitution varSubst = new ExprSubstitution();
      ExpressionPattern exprPattern = null;
      Expression expression = null;
      if (noEmpty) {
        PatternResult result = checkElimPattern(type, pattern, forceInvariant ? BindingVariance.INVARIANT : parameters.getVariance(), newBindings, varSubst, patternSubst, reversePatternSubst, errorExpr);
        exprPattern = result.pattern();
        expression = result.expression();
        if (!result.noEmpty()) {
          noEmpty = false;
        }
        substitution.addSubst(varSubst);
        idpSubst.addSubst(varSubst);
      }
      if (exprPattern == null) {
        exprPattern = pattern.toExpressionPattern(type);
        if (exprPattern == null) {
          throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Cannot convert pattern", mySourceNode), errorExpr));
        }
      }
      exprPatterns.add(exprPattern);
      if (expression == null) {
        expression = exprPattern.toExpression();
      }
      if (expression != null) {
        for (int i = typeConstructorFunCalls.size() - 1; i >= 0; i--) {
          expression = TypeConstructorExpression.match(typeConstructorFunCalls.get(i), expression);
        }
        if (expression != null) {
          expression = expression.subst(varSubst);
          substitution.add(parameters, expression);
        }
      }
      if (exprs != null) {
        exprs.add(expression);
      }
      parameters = parameters.getNext();
    }

    if (parameters.hasNext()) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Not enough patterns", mySourceNode), errorExpr));
    }

    return noEmpty;
  }

  private DependentLink checkStitchedPatterns(Collection<? extends Pattern> patterns, DependentLink link, Expression errorExpr) {
    for (Pattern pattern : patterns) {
      if (pattern instanceof BindingPattern || pattern instanceof EmptyPattern) {
        if (pattern.getFirstBinding() != link || pattern instanceof BindingPattern && pattern.getBinding() != pattern.getFirstBinding()) {
          throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("", mySourceNode), errorExpr));
        }
        link = link.getNext();
      } else if (pattern instanceof ConstructorPattern) {
        link = checkStitchedPatterns(pattern.getSubPatterns(), link, errorExpr);
      } else {
        throw new IllegalStateException();
      }
    }
    return link;
  }

  void checkElimBody(FunctionDefinition definition, ElimBody elimBody, DependentLink parameters, Expression type, BigInteger level, Expression errorExpr, boolean isSFunc, PatternTypechecking.Mode mode) {
    List<ExtElimClause> exprClauses = new ArrayList<>();
    for (ElimClause<Pattern> clause : elimBody.getClauses()) {
      DependentLink firstBinding = Pattern.getFirstBinding(clause.getPatterns());
      checkStitchedPatterns(clause.getPatterns(), firstBinding, errorExpr);

      ExprSubstitution substitution = new ExprSubstitution();
      ExprSubstitution idpSubst = new ExprSubstitution();
      ExprSubstitution patternSubst = new ExprSubstitution();
      List<ExpressionPattern> exprPatterns = new ArrayList<>();
      exprClauses.add(new ExtElimClause(exprPatterns, clause.getExpression(), idpSubst));
      boolean noEmpty = checkElimPatterns(parameters, false, clause.getPatterns(), substitution, new ArrayList<>(), idpSubst, patternSubst, new ExprSubstitution(), errorExpr, exprPatterns, null);
      for (Map.Entry<Binding, Expression> entry : patternSubst.getEntries()) {
        Expression actualType = entry.getKey().getType();
        Expression expectedType = entry.getValue().getType().subst(idpSubst);
        if (!new CompareVisitor(myEquations, CMP.LE, mySourceNode).normalizedCompare(actualType.normalize(NormalizationMode.WHNF), expectedType, UniverseExpression.OMEGA, false)) {
          throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(expectedType, actualType, mySourceNode), errorExpr));
        }
      }
      if (noEmpty) {
        if (clause.getExpression() != null) {
          substitution.addSubst(idpSubst);
          if (clause.getExpression() instanceof CaseExpression) {
            checkCase((CaseExpression) clause.getExpression(), type.subst(substitution), level);
          } else {
            clause.getExpression().accept(this, type.subst(substitution));
          }
        } else {
          throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("The right hand side cannot be omitted without absurd pattern", mySourceNode), errorExpr));
        }
      }

      freeDependentLink(firstBinding);
    }

    if (level == null) {
      DefCallExpression defCall = type.cast(DefCallExpression.class);
      if (defCall != null) {
        level = defCall.getUseLevel();
      } else {
        defCall = type.getPiParameters(null, false).cast(DefCallExpression.class);
        if (defCall != null) {
          level = defCall.getUseLevel();
        }
      }
    }

    Sort sort = type.getSortOfType();
    ErrorReporter errorReporter = new MyErrorReporter(errorExpr);
    ElimBody newBody = new ElimTypechecking(errorReporter, myEquations, type, mode, level, sort != null ? sort.getHLevel() : ConstLevel.INFINITY, isSFunc, null, 0, mySourceNode).typecheckElim(exprClauses, parameters);
    if (newBody == null) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Cannot check the body", mySourceNode), errorExpr));
    }
    if (!new CompareVisitor(myEquations, CMP.LE, mySourceNode).compare(newBody.getElimTree(), elimBody.getElimTree())) {
      throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("The elim tree of the body is incorrect", mySourceNode), errorExpr));
    }

    if (!(isSFunc && sort != null && sort.isProp())) {
      new ConditionsChecking(myEquations, errorReporter, mySourceNode).check(elimBody, exprClauses, null, definition);
    }
  }

  private static class MyErrorReporter implements ErrorReporter {
    final Expression errorExpr;

    private MyErrorReporter(Expression errorExpr) {
      this.errorExpr = errorExpr;
    }

    @Override
    public void report(GeneralError error) {
      if (error.level == GeneralError.Level.ERROR || error.level == GeneralError.Level.GOAL) {
        throw new CoreException(CoreErrorWrapper.make(error, errorExpr));
      }
    }
  }

  Expression checkCase(CaseExpression expr, Expression expectedType, BigInteger level) {
    ExprSubstitution substitution = new ExprSubstitution();
    checkList(expr.getArguments(), expr.getParameters(), substitution, LevelSubstitution.EMPTY, expr);
    checkDependentLink(expr.getParameters(), UniverseExpression.INF_OMEGA, expr, false, false);
    expr.getResultType().accept(this, UniverseExpression.INF_OMEGA);

    BigInteger level2 = expr.getResultTypeLevel() == null ? null : checkLevelProof(expr.getResultTypeLevel(), expr.getResultType());

    freeDependentLink(expr.getParameters());
    checkElimBody(null, expr.getElimBody(), expr.getParameters(), expr.getResultType(), level == null ? level2 : level2 == null ? level : level.min(level2), expr, expr.isSCase(), PatternTypechecking.Mode.CASE);
    return check(expectedType, expr.getResultType().subst(substitution), expr);
  }

  @Override
  public Expression visitCase(CaseExpression expr, Expression expectedType) {
    return checkCase(expr, expectedType, null);
  }

  @Override
  public Expression visitOfType(OfTypeExpression expr, Expression expectedType) {
    expr.getTypeOf().accept(this, UniverseExpression.OMEGA);
    return check(expectedType, expr.getExpression().accept(this, expr.getTypeOf()), expr);
  }

  @Override
  public Expression visitInteger(IntegerExpression expr, Expression expectedType) {
    return check(expectedType, ExpressionFactory.Fin(expr.suc()), expr);
  }

  @Override
  public Expression visitTypeConstructor(TypeConstructorExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkTypeConstructor);
  }

  private Expression checkTypeConstructor(TypeConstructorExpression expr) {
    if (expr.getDefinition().getReallyActualBody() instanceof ElimBody) {
      List<? extends ElimClause<Pattern>> clauses = ((ElimBody) expr.getDefinition().getReallyActualBody()).getClauses();
      if (expr.getClauseIndex() >= clauses.size()) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Index " + expr.getClauseIndex() + " is too big. The number of clauses is " + clauses.size(), mySourceNode), expr));
      }
    }
    LevelSubstitution levelSubst = expr.getType().getLevelSubstitution();
    ExprSubstitution substitution = new ExprSubstitution();
    checkList(expr.getClauseArguments(), expr.getParameters(), substitution, levelSubst, expr);
    expr.getArgument().accept(this, expr.getArgumentType());
    return expr.getType();
  }

  @Override
  public Expression visitTypeDestructor(TypeDestructorExpression expr, Expression expectedType) {
    Expression argType = expr.getArgument().getType().normalize(NormalizationMode.WHNF);
    if (!(argType instanceof FunCallExpression && ((FunCallExpression) argType).getDefinition() == expr.getDefinition())) {
      throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.refDoc(expr.getDefinition().getRef()), argType, mySourceNode), expr));
    }
    return check(expectedType, expr.getType(), expr);
  }

  @Override
  public Expression visitArray(ArrayExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkArray);
  }

  private Expression checkArray(ArrayExpression expr) {
    Expression length;
    Expression tailLength = null;
    if (expr.getTail() == null) {
      length = new SmallIntegerExpression(expr.getElements().size());
    } else {
      if (expr.getElements().isEmpty()) {
        throw new CoreException(CoreErrorWrapper.make(new TypecheckingError("Empty array with a tail", mySourceNode), expr));
      }
      tailLength = FieldCallExpression.make(Prelude.ARRAY_LENGTH, expr.getTail());
      int s = expr.getElements().size() - 1;
      for (int i = 0; i < s; i++) {
        tailLength = Suc(tailLength);
      }
      length = Suc(tailLength);
    }
    expr.getElementsType().accept(this, new PiExpression(new TypedSingleDependentLink(true, null, DataCallExpression.make(Prelude.FIN, Levels.EMPTY, Collections.singletonList(length))), new UniverseExpression(Sort.INFINITY)));
    List<Expression> elements = expr.getElements();
    for (int i = 0; i < elements.size(); i++) {
      elements.get(i).accept(this, AppExpression.make(expr.getElementsType(), new SmallIntegerExpression(i), true));
    }
    if (expr.getTail() != null) {
      TypedSingleDependentLink lamParam = new TypedSingleDependentLink(true, "j", DataCallExpression.make(Prelude.FIN, Levels.EMPTY, Collections.singletonList(tailLength)));
      expr.getTail().accept(this, new ClassCallExpression(Prelude.DEP_ARRAY, Levels.EMPTY, new SingletonMap<>(Prelude.ARRAY_ELEMENTS_TYPE, new LamExpression(lamParam, AppExpression.make(expr.getElementsType(), Suc(new ReferenceExpression(lamParam)), true)))));
    }
    return expr.getType();
  }

  @Override
  public Expression visitPath(PathExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkPath);
  }

  private Expression checkPath(PathExpression expr) {
    boolean isDirected = expr.isDirected();
    expr.getArgumentType().accept(this, new PiExpression(isDirected ? UnusedDirectedIntervalDependentLink.INSTANCE : UnusedIntervalDependentLink.INSTANCE, UniverseExpression.OMEGA));
    TypedSingleDependentLink param = new TypedSingleDependentLink(true, "i", isDirected ? ExpressionFactory.DI() : ExpressionFactory.Interval(), false, isDirected ? BindingVariance.COVARIANT : BindingVariance.INVARIANT);
    expr.getArgument().accept(this, new PiExpression(param, AppExpression.make(expr.getArgumentType(), new ReferenceExpression(param), true)));
    return expr.getType();
  }

  @Override
  public Expression visitPathType(PathTypeExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkPathType);
  }

  private Expression checkPathType(PathTypeExpression expr) {
    DataDefinition definition = expr.getDefinition();
    checkList(Arrays.asList(expr.getArgumentType(), expr.getLeftArgument(), expr.getRightArgument()), definition.getParameters(), new ExprSubstitution(), Levels.EMPTY.makeSubstitution(definition), expr);
    return myTypeVisitor.visitPathType(expr, null);
  }

  @Override
  public Expression visitAt(AtExpression expr, Expression expectedType) {
    return checkOnce(expr, expectedType, this::checkAt);
  }

  private Expression checkAt(AtExpression expr) {
    boolean directed = expr.isDirected();
    Expression type = expr.getPathArgument().accept(this, null).normalize(NormalizationMode.WHNF);
    if (!(type instanceof PathTypeExpression pathType && pathType.isDirected() == directed)) {
      throw new CoreException(CoreErrorWrapper.make(new TypeMismatchError(DocFactory.refDoc((directed ? Prelude.DPATH : Prelude.PATH).getRef()), type, mySourceNode), expr.getPathArgument()));
    }
    expr.getIntervalArgument().accept(this, directed ? ExpressionFactory.DI() : Interval());
    return AppExpression.make(pathType.getArgumentType(), expr.getIntervalArgument(), true);
  }
}
