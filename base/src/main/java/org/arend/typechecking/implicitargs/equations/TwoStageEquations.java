package org.arend.typechecking.implicitargs.equations;

import org.arend.core.context.Utils;
import org.arend.core.context.binding.Binding;
import org.arend.core.context.binding.LevelVariable;
import org.arend.core.context.binding.inference.DerivedInferenceVariable;
import org.arend.core.context.binding.inference.InferenceLevelVariable;
import org.arend.core.context.binding.inference.InferenceVariable;
import org.arend.core.context.binding.inference.MetaInferenceVariable;
import org.arend.core.context.binding.inference.TypeClassInferenceVariable;
import org.arend.core.context.param.SingleDependentLink;
import org.arend.core.context.param.TypedSingleDependentLink;
import org.arend.core.definition.ClassDefinition;
import org.arend.core.definition.ClassField;
import org.arend.core.expr.*;
import org.arend.core.expr.visitor.CompareVisitor;
import org.arend.core.expr.visitor.FreeVariablesCollector;
import org.arend.core.expr.visitor.ElimBindingVisitor;
import org.arend.core.sort.Level;
import org.arend.core.sort.Sort;
import org.arend.core.sort.SortExpression;
import org.arend.core.subst.*;
import org.arend.ext.core.level.LevelSubstitution;
import org.arend.ext.core.expr.CoreExpression;
import org.arend.ext.core.ops.CMP;
import org.arend.ext.core.ops.NormalizationMode;
import org.arend.ext.error.LocalError;
import org.arend.prelude.Prelude;
import org.arend.term.concrete.Concrete;
import org.arend.typechecking.TypecheckerState;
import org.arend.typechecking.computation.ComputationRunner;
import org.arend.typechecking.error.local.SolveEquationError;
import org.arend.typechecking.error.local.SolveEquationsError;
import org.arend.typechecking.error.local.SolveLevelEquationsError;
import org.arend.typechecking.visitor.CheckTypeVisitor;
import org.arend.typechecking.visitor.FindSubexpressionVisitor;
import org.arend.typechecking.visitor.SearchVisitor;
import org.arend.ext.util.Pair;

import java.math.BigInteger;
import java.util.*;

import static org.arend.core.expr.ExpressionFactory.Nat;

public class TwoStageEquations implements Equations {
  private List<Equation> myEquations = new ArrayList<>();
  private final List<Equation> myDeferredMetaEquations = new ArrayList<>();
  private final List<LevelEquation<LevelVariable>> myLevelEquations = new ArrayList<>();
  private final List<AbstractEquation<Level>> myDeferredMaxLevelEquations = new ArrayList<>();
  private final List<AbstractEquation<SortExpression>> mySortExpressionEquations = new ArrayList<>();
  private final List<InferenceLevelVariable> myLevelVariables = new ArrayList<>();
  private final CheckTypeVisitor myVisitor;
  private final Map<InferenceVariable, Expression> myNotSolvableFromEquationsVars = new HashMap<>();

  public TwoStageEquations(CheckTypeVisitor visitor) {
    myVisitor = visitor;
  }

  @Override
  public Boolean solveInstance(TypeClassInferenceVariable variable, FieldCallExpression fieldCall, Expression expr) {
    ComputationRunner.checkCanceled();
    ClassDefinition classDef = variable.getClassDefinition();
    if (classDef == null) {
      return null;
    }
    if (classDef.getClassifyingField() == fieldCall.getDefinition() && expr.getStuckInferenceVariable() == null) {
      // If expr is the classifying field of a partially inferred value of a subclass, then the variable should be solved by this value.
      // An instance found for the normalized classifying expression might have the same form with new inference variables, and so on.
      if (expr.getUnderlyingExpression() instanceof FieldCallExpression exprFieldCall && exprFieldCall.getDefinition() == fieldCall.getDefinition() &&
          exprFieldCall.getArgument().accept(new FindSubexpressionVisitor(sub -> sub instanceof InferenceReferenceExpression infRef && infRef.getVariable() != null ? CoreExpression.FindAction.STOP : CoreExpression.FindAction.CONTINUE), null) &&
          exprFieldCall.getArgument().getType().normalize(NormalizationMode.WHNF) instanceof ClassCallExpression classCall && classCall.getDefinition().isSubClassOf(classDef)) {
        return null;
      }
      Expression result = variable.getInstance(myVisitor.getInstancePool(), expr, null, variable.getSourceNode());
      return result == null ? null : solve(variable, result.normalize(NormalizationMode.WHNF), false) != SolveResult.SOLVED;
    }
    return null;
  }

  /**
   * Reverses the substitutions of {@code expr} so that an equation {@code expr == other} can be transformed into an equation on the underlying expression.
   * This is possible only if {@code other} does not refer to bindings that are substituted since such bindings cannot occur in {@code expr}.
   */
  private static Pair<Expression, ExprSubstitution> reverseSubstitution(Expression expr, Expression other) {
    ExprSubstitution totalSubst = new ExprSubstitution();
    Set<Binding> otherFreeVars = null;
    while (expr instanceof SubstExpression) {
      ExprSubstitution reversedSubst = new ExprSubstitution();
      for (Map.Entry<Binding, Expression> entry : ((SubstExpression) expr).getSubstitution().getEntries()) {
        if (otherFreeVars == null) {
          otherFreeVars = FreeVariablesCollector.getFreeVariables(other);
        }
        if (otherFreeVars.contains(entry.getKey())) {
          return null;
        }
        if (entry.getValue() instanceof ReferenceExpression) {
          reversedSubst.add(((ReferenceExpression) entry.getValue()).getBinding(), new ReferenceExpression(entry.getKey()));
        } else {
          return null;
        }
      }
      expr = ((SubstExpression) expr).getExpression();
      totalSubst.addSubst(reversedSubst);
    }
    return new Pair<>(expr, totalSubst);
  }

  /**
   * Checks if the type of {@code expr} is a universe or {@code Fin n}.
   * Avoids computing the type when the answer is determined by the shape of {@code expr} since computing the sort might be expensive.
   */
  private static boolean hasUniverseOrFinType(Expression expr) {
    if (expr instanceof DataCallExpression || expr instanceof PathTypeExpression || expr instanceof UniverseExpression) {
      return true;
    }
    if (expr instanceof LamExpression) {
      return false;
    }
    if (expr instanceof FunCallExpression funCall && funCall.getDefinition().status().headerIsOK() && funCall.getDefinition().getResultType() instanceof UniverseExpression) {
      return true;
    }
    Expression type = expr.getType().normalize(NormalizationMode.WHNF);
    return type instanceof UniverseExpression || type instanceof DataCallExpression dataCall && dataCall.getDefinition() == Prelude.FIN;
  }

  @Override
  public boolean addEquation(Expression origExpr1, Expression origExpr2, Expression type, CMP cmp, Concrete.SourceNode sourceNode, InferenceVariable stuckVar1, InferenceVariable stuckVar2, boolean normalize) {
    origExpr1 = origExpr1.accept(new UnfoldVisitor(Collections.emptySet(), null, false, UnfoldVisitor.UnfoldFields.ONLY_PARAMETERS), null);
    origExpr2 = origExpr2.accept(new UnfoldVisitor(Collections.emptySet(), null, false, UnfoldVisitor.UnfoldFields.ONLY_PARAMETERS), null);
    Expression expr1 = normalize ? origExpr1.normalize(NormalizationMode.WHNF) : origExpr1;
    Expression expr2 = normalize ? origExpr2.normalize(NormalizationMode.WHNF) : origExpr2;
    if (expr1 instanceof SubstExpression && !(expr2 instanceof SubstExpression)) {
      Pair<Expression, ExprSubstitution> pair = reverseSubstitution(expr1, expr2);
      if (pair != null) {
        origExpr1 = expr1 = pair.proj1;
        SubstVisitor substVisitor = new SubstVisitor(pair.proj2, LevelSubstitution.EMPTY, false);
        expr2 = expr2.accept(substVisitor, null);
        origExpr2 = normalize ? origExpr2.accept(substVisitor, null) : expr2;
      }
    } else if (expr2 instanceof SubstExpression && !(expr1 instanceof SubstExpression)) {
      Pair<Expression, ExprSubstitution> pair = reverseSubstitution(expr2, expr1);
      if (pair != null) {
        origExpr2 = expr2 = pair.proj1;
        SubstVisitor substVisitor = new SubstVisitor(pair.proj2, LevelSubstitution.EMPTY, false);
        expr1 = expr1.accept(substVisitor, null);
        origExpr1 = normalize ? origExpr1.accept(substVisitor, null) : expr1;
      }
    }
    InferenceVariable inf1 = expr1.getInferenceVariable();
    InferenceVariable inf2 = expr2.getInferenceVariable();

    // expr1 == expr2 == ?x
    if (inf1 == inf2 && inf1 != null) {
      return true;
    }

    if (inf1 == null && inf2 == null) {
      // expr1 == field call
      FieldCallExpression fieldCall1 = expr1.dropArguments().cast(FieldCallExpression.class);
      InferenceVariable variable = fieldCall1 == null ? null : fieldCall1.getArgument().getInferenceVariable();
      if (variable instanceof TypeClassInferenceVariable) {
        // expr1 == class field call
        Boolean result = solveInstance((TypeClassInferenceVariable) variable, fieldCall1, expr2);
        if (result != null) {
          return result || CompareVisitor.compare(this, cmp, expr1, expr2, type, sourceNode);
        }
      }

      // expr2 == field call
      if (variable == null) {
        FieldCallExpression fieldCall2 = expr2.dropArguments().cast(FieldCallExpression.class);
        variable = fieldCall2 == null ? null : fieldCall2.getArgument().getInferenceVariable();
        if (variable instanceof TypeClassInferenceVariable) {
          // expr2 == class field call
          Boolean result = solveInstance((TypeClassInferenceVariable) variable, fieldCall2, expr1);
          if (result != null) {
            return result || CompareVisitor.compare(this, cmp, expr1, expr2, type, sourceNode);
          }
        }
      }
    }

    CMP origCmp = cmp;

    // expr1 == ?x && expr2 /= ?y || expr1 /= ?x && expr2 == ?y
    if (inf1 == null && inf2 != null && inf2.isSolvableFromEquations() || inf2 == null && inf1 != null && inf1.isSolvableFromEquations()) {
      InferenceVariable cInf = inf1 != null ? inf1 : inf2;
      Expression cType = inf1 != null ? expr2 : expr1;

      if (inf1 != null) {
        cmp = cmp.not();
      }

      // cType /= Pi, cType /= Type, cType /= Class, cType /= stuck on ?X
      if (!(cType instanceof PiExpression) && !(cType instanceof UniverseExpression) && (!(cType instanceof ClassCallExpression) || cmp == CMP.GE && ((ClassCallExpression) cType).getNumberOfNotImplementedFields() == 0) && cType.getStuckInferenceVariable() == null) {
        cmp = CMP.EQ;
      }

      if (cType instanceof UniverseExpression && ((UniverseExpression) cType).getSortExpression().isProp()) {
        if (cmp == CMP.GE) {
          cmp = CMP.EQ;
        }
      }

      // If cType is not pi, classCall, universe, or a stuck expression, then solve immediately.
      if (cmp != CMP.EQ) {
        Expression cod = cType;
        while (cod instanceof PiExpression) {
          cod = ((PiExpression) cod).getCodomain().getUnderlyingExpression();
        }
        if (!(cod instanceof ClassCallExpression) && !(cod instanceof UniverseExpression) && cod.getStuckInferenceVariable() == null) {
          cmp = CMP.EQ;
        }
      }

      // ?x == _
      if (cmp == CMP.EQ) {
        InferenceReferenceExpression infRef = cType instanceof FieldCallExpression ? ((FieldCallExpression) cType).getArgument().cast(InferenceReferenceExpression.class) : null;
        if (infRef == null || !(infRef.getVariable() instanceof TypeClassInferenceVariable)) {
          boolean useOrig = !hasUniverseOrFinType(cType);
          Expression solution = useOrig ? (inf1 != null ? origExpr2 : origExpr1) : cType;
          if (solve(cInf, solution, false, cInf instanceof TypeClassInferenceVariable, true, true) != SolveResult.NOT_SOLVED) {
            return true;
          }
          if (useOrig && solution != cType && solve(cInf, cType, false, cInf instanceof TypeClassInferenceVariable, true, true) != SolveResult.NOT_SOLVED) {
            return true;
          }
        }
      }

      // ?x <> Pi
      if (cType instanceof PiExpression) {
        List<PiExpression> pis = new ArrayList<>();
        Expression cod = cType;
        while (cod instanceof PiExpression) {
          pis.add((PiExpression) cod);
          cod = ((PiExpression) cod).getCodomain().normalize(NormalizationMode.WHNF);
        }

        // The solution below replaces the codomain with a new variable, so solve cannot detect that the type is infinite.
        // In this case, the equation for the new variable has the same form as this one, and this would go on forever.
        if (isConnected(cod, cInf)) {
          inferenceError(cInf, cType);
          return true;
        }

        try (var ignore = new Utils.RefContextSaver(myVisitor.getContext(), myVisitor.getLocalExpressionPrettifier())) {
          for (PiExpression pi : pis) {
            for (SingleDependentLink link = pi.getParameters(); link.hasNext(); link = link.getNext()) {
              myVisitor.addBinding(null, link);
            }
          }
          InferenceVariable infVar = new DerivedInferenceVariable(cInf.getName() + "-cod", cInf, UniverseExpression.OMEGA, myVisitor.getAllBindings());
          infVar.setType(new UniverseExpression(new SortExpression.InfVar(infVar)));
          infVar.setHLevel(cInf.getHLevel());
          Expression newRef = InferenceReferenceExpression.make(infVar, this);
          Expression solution = newRef;
          for (int i = pis.size() - 1; i >= 0; i--) {
            solution = new PiExpression(pis.get(i).getParameters(), solution);
          }
          return switch (solve(cInf, solution, false)) {
            case SOLVED -> addEquation(cod, newRef, UniverseExpression.OMEGA, cmp, sourceNode, cod.getStuckInferenceVariable(), infVar);
            case ERROR -> true;
            case NOT_SOLVED -> false;
          };
        }
      }

      // ?x <> Type
      if (cmp == CMP.LE && cType instanceof UniverseExpression universe && universe.getSortExpression() instanceof SortExpression.Const(Sort sort) && sort.getHLevel().isInfinity()) {
        if (sort.getPLevel().isInfinity()) {
          solve(cInf, cType, false);
          return true;
        }
        InferenceLevelVariable pl = new InferenceLevelVariable(sourceNode, true);
        addVariable(pl);
        Sort genSort = new Sort(new Level(pl), sort.getHLevel());
        solve(cInf, new UniverseExpression(genSort), false);
        return Sort.compare(sort, genSort, cmp, this, sourceNode);
      }
    }

    if (cmp == CMP.EQ && (inf1 != null && inf2 == null && expr2.getInferenceVariable(true) == null || inf2 != null && inf1 == null && expr1.getInferenceVariable(true) == null)) {
      Expression prev = myNotSolvableFromEquationsVars.putIfAbsent(inf1 != null ? inf1 : inf2, inf1 != null ? expr2 : expr1);
      if (prev != null) {
        Expression normalizedPrev = prev.normalize(NormalizationMode.WHNF);
        if (normalizedPrev instanceof InferenceReferenceExpression infRefExpr) {
          if (infRefExpr.getInferenceVariable().equals(inf1 != null ? inf1 : inf2)) {
            myNotSolvableFromEquationsVars.put(inf1 != null ? inf1 : inf2, inf1 != null ? expr2 : expr1);
          } else {
            myNotSolvableFromEquationsVars.put(inf1 != null ? inf1 : inf2, inf1 != null ? expr2 : expr1);
            myNotSolvableFromEquationsVars.put(infRefExpr.getInferenceVariable(), inf1 != null ? expr2 : expr1);
          }
        } else {
          return CompareVisitor.compare(this, CMP.EQ, prev, inf1 != null ? expr2 : expr1, type, sourceNode);
        }
      }
    }

    Equation equation = new Equation(expr1, expr2, type, origCmp, sourceNode);
    myEquations.add(equation);
    if (inf1 != null && inf2 != null) {
      inf1.addListener(equation);
      inf2.addListener(equation);
    } else {
      if (stuckVar1 != null) {
        stuckVar1.addListener(equation);
      }
      if (stuckVar2 != null) {
        stuckVar2.addListener(equation);
      }
    }

    return true;
  }

  /**
   * Checks if {@code expr} is a variable which is equal to {@code var} or linked to it by a chain of postponed equations between variables.
   * Subtyping preserves the shape of a type, so such variables have the same number of \Pi-parameters.
   */
  private boolean isConnected(Expression expr, InferenceVariable var) {
    InferenceVariable start = expr.getInferenceVariable(true);
    if (start == null) return false;

    Set<InferenceVariable> visited = new HashSet<>();
    Deque<InferenceVariable> toVisit = new ArrayDeque<>();
    toVisit.add(start);
    while (!toVisit.isEmpty()) {
      InferenceVariable current = toVisit.pop();
      if (current == var) return true;
      if (!visited.add(current)) continue;
      for (Equation equation : myEquations) {
        InferenceVariable var1 = equation.expr1.getInferenceVariable(true);
        InferenceVariable var2 = equation.expr2.getInferenceVariable(true);
        if (var1 == current && var2 != null) toVisit.add(var2);
        if (var2 == current && var1 != null) toVisit.add(var1);
      }
    }
    return false;
  }

  private boolean addLevelEquation(final LevelVariable var1, LevelVariable var2, BigInteger constant, BigInteger maxConstant, Concrete.SourceNode sourceNode) {
    // 0 <= max(_ + c, +-d) // 6
    if (var1 == null && constant.compareTo(BigInteger.ZERO) >= 0) {
      return true;
    }

    // _ <= max(-c, -d), _ <= max(l - c, -d) // 6
    if (!(var2 instanceof InferenceLevelVariable) && maxConstant.compareTo(BigInteger.ZERO) < 0 && constant.compareTo(BigInteger.ZERO) < 0) {
      myVisitor.getErrorReporter().report(new SolveLevelEquationsError(Collections.singletonList(new LevelEquation<>(var1, var2, constant)), sourceNode));
      return false;
    }

    // l <= max(l' +- c, +d), l <= max(+-c, +-d) // 6
    if (var1 != null && !(var1 instanceof InferenceLevelVariable) && !(var2 instanceof InferenceLevelVariable)) {
      if (!(var2 != null && constant.compareTo(BigInteger.ZERO) >= 0 && var1.compare(var2, CMP.LE))) {
        myVisitor.getErrorReporter().report(new SolveLevelEquationsError(Collections.singletonList(new LevelEquation<>(var1, var2, constant, maxConstant)), sourceNode));
        return false;
      }
      return true;
    }

    myLevelEquations.add(new LevelEquation<>(var1, var2, constant, maxConstant));
    return true;
  }

  @Override
  public boolean solve(Expression expr1, Expression expr2, Expression type, CMP cmp, Concrete.SourceNode sourceNode) {
    if (!CompareVisitor.compare(this, cmp, expr1, expr2, type, sourceNode)) {
      myVisitor.getErrorReporter().report(new SolveEquationError(myVisitor.getExpressionPrettifier(), expr1, expr2, sourceNode));
      return false;
    } else {
      return true;
    }
  }

  private boolean addEquationLE(Level level1, Level level2, Concrete.SourceNode sourceNode) {
    if (level2.getVarPairs().size() > 1) {
      myDeferredMaxLevelEquations.add(new AbstractEquation<>(level1, level2, CMP.LE, sourceNode));
      return true;
    }

    Map.Entry<LevelVariable,BigInteger> entry2 = level2.getVarPairs().isEmpty() ? null : level2.getVarPairs().iterator().next();
    for (Map.Entry<LevelVariable, BigInteger> entry1 : level1.getVarPairs()) {
      if (!addLevelEquation(entry1.getKey(), entry2 == null ? null : entry2.getKey(), (entry2 == null ? level2.getConstant() : entry2.getValue()).subtract(entry1.getValue()), level2.getConstant().subtract(entry1.getValue()), sourceNode)) return false;
    }

    if (level1.getConstant().compareTo(level2.getConstant()) > 0) {
      if (!addLevelEquation(null, entry2 == null ? null : entry2.getKey(), (entry2 == null ? level2.getConstant() : entry2.getValue()).subtract(level1.getConstant()), BigInteger.valueOf(-1), sourceNode)) return false;
    }

    if (level1.isClosed() && level2.getSingleVar() instanceof InferenceLevelVariable infVar) {
      myLevelEquations.add(new LevelEquation<>(null, infVar, BigInteger.ZERO, BigInteger.ZERO));
    }

    return true;
  }

  @Override
  public boolean addEquation(Level level1, Level level2, CMP cmp, Concrete.SourceNode sourceNode) {
    if (level1.isInfinity() && level2.isInfinity() || level1.isInfinity() && cmp == CMP.GE || level2.isInfinity() && cmp == CMP.LE) {
      return true;
    }
    if (level1.isInfinity() || level2.isInfinity()) {
      myVisitor.getErrorReporter().report(new SolveLevelEquationsError(Collections.singletonList(new Pair<>(Level.INFINITY, level1.isInfinity() ? level2 : level1)), sourceNode));
      return false;
    }

    if (cmp == CMP.LE || cmp == CMP.EQ) {
      if (!addEquationLE(level1, level2, sourceNode)) return false;
    }
    if (cmp == CMP.GE || cmp == CMP.EQ) {
      if (!addEquationLE(level2, level1, sourceNode)) return false;
    }

    return true;
  }

  @Override
  public boolean addEquation(SortExpression sort1, SortExpression sort2, CMP cmp, Concrete.SourceNode sourceNode) {
    mySortExpressionEquations.add(new AbstractEquation<>(sort1, sort2, cmp, sourceNode));
    return true;
  }

  @Override
  public LevelEquationsSolver makeLevelEquationsSolver() {
    for (AbstractEquation<SortExpression> equation : mySortExpressionEquations) {
      Sort sort1 = equation.left().withInfLevel();
      Sort sort2 = equation.right().withInfLevel();
      if (!Sort.compare(sort1, sort2, equation.cmp(), this, equation.sourceNode())) {
        myVisitor.getErrorReporter().report(new SolveEquationError(myVisitor.getExpressionPrettifier(), new UniverseExpression(sort1), new UniverseExpression(sort2), equation.sourceNode()));
      }
    }
    mySortExpressionEquations.clear();

    LevelEquationsSolver solver = new LevelEquationsSolver(myLevelEquations, myDeferredMaxLevelEquations, myLevelVariables, myVisitor.getErrorReporter());
    myLevelEquations.clear();
    myDeferredMaxLevelEquations.clear();
    return solver;
  }

  @Override
  public void finalizeEquations(LevelSubstitution levelSubstitution, Concrete.SourceNode sourceNode) {
    for (Equation equation : myEquations) {
      equation.expr1 = equation.expr1.subst(levelSubstitution);
      equation.expr2 = equation.expr2.subst(levelSubstitution);
      if (equation.type != null) {
        equation.type = equation.type.subst(levelSubstitution);
      }
    }

    for (Iterator<Equation> iterator = myEquations.iterator(); iterator.hasNext(); ) {
      Equation equation = iterator.next();
      if (isStuckOnDeferredMeta(equation.expr1) || isStuckOnDeferredMeta(equation.expr2)) {
        // Deferred metas may be invoked after this point; the equation is checked when the corresponding variable is solved
        iterator.remove();
        myDeferredMetaEquations.add(equation);
        continue;
      }
      Expression stuckExpr = equation.expr2.getStuckExpression();
      if (stuckExpr != null && (stuckExpr.isInstance(InferenceReferenceExpression.class) || stuckExpr.isError())) {
        iterator.remove();
      } else {
        stuckExpr = equation.expr1.getStuckExpression();
        if (stuckExpr != null && (stuckExpr.isInstance(InferenceReferenceExpression.class) || stuckExpr.isError())) {
          iterator.remove();
        }
      }
    }
    if (!myEquations.isEmpty()) {
      myVisitor.getErrorReporter().report(new SolveEquationsError(myVisitor.getExpressionPrettifier(), new ArrayList<>(myEquations), sourceNode));
    }

    myEquations.clear();
    myNotSolvableFromEquationsVars.clear();
  }

  @Override
  public boolean addVariable(InferenceLevelVariable var) {
    myLevelVariables.add(var);
    return true;
  }

  private static boolean isStuckOnDeferredMeta(Expression expr) {
    InferenceVariable var = expr.getStuckInferenceVariable();
    return var instanceof MetaInferenceVariable && !var.isSolved();
  }

  @Override
  public boolean remove(Equation equation) {
    return myEquations.remove(equation) || myDeferredMetaEquations.remove(equation);
  }

  @Override
  public boolean isUniverseVariable(InferenceVariable var) {
    for (Equation equation : myEquations) {
      if (equation.expr1.getUnderlyingExpression() instanceof InferenceReferenceExpression refExpr1 && refExpr1.getVariable() == var && equation.expr2.isInstance(UniverseExpression.class) ||
          equation.expr2.getUnderlyingExpression() instanceof InferenceReferenceExpression refExpr2 && refExpr2.getVariable() == var && equation.expr1.isInstance(UniverseExpression.class)) {
        return true;
      }
    }
    return false;
  }

  @Override
  public void solveEquations() {
    for (Equation equation : myEquations) {
      equation.expr1 = equation.expr1.normalize(NormalizationMode.WHNF);
      equation.expr2 = equation.expr2.normalize(NormalizationMode.WHNF);
    }

    for (int i = 0; i < myEquations.size(); i++) {
      Equation equation = myEquations.get(i);
      if (equation.expr1 instanceof DataCallExpression && equation.expr2 instanceof DataCallExpression && ((DataCallExpression) equation.expr1).getDefinition() == Prelude.FIN && ((DataCallExpression) equation.expr2).getDefinition() == Prelude.FIN) {
        myEquations.remove(i--);
        Expression arg1 = ((DataCallExpression) equation.expr1).getDefCallArguments().getFirst();
        Expression arg2 = ((DataCallExpression) equation.expr2).getDefCallArguments().getFirst();
        if (!CompareVisitor.compare(this, CMP.EQ, arg1, arg2, Nat(), equation.sourceNode)) {
          myVisitor.getErrorReporter().report(new SolveEquationsError(myVisitor.getExpressionPrettifier(), Collections.singletonList(new Equation(arg1, arg2, Nat(), CMP.EQ, equation.sourceNode)), equation.sourceNode));
        }
      }
    }

    while (!myEquations.isEmpty()) {
      if (!solveEquationEq()) {
        break;
      }
    }

    while (!myEquations.isEmpty()) {
      if (!solveClassCalls(CMP.LE) && !solveClassCalls(CMP.GE)) {
        break;
      }
    }
  }

  @Override
  public boolean supportsLevels() {
    return true;
  }

  @Override
  public boolean supportsExpressions() {
    return true;
  }

  @Override
  public void saveState(TypecheckerState state) {
    state.equations = new ArrayList<>(myEquations);
    state.numberOfLevelVariables = myLevelVariables.size();
    state.numberOfLevelEquations = myLevelEquations.size();
    state.numberOfDeferredMaxLevelEquations = myDeferredMaxLevelEquations.size();
    state.numberOfSortExpressionEquations = mySortExpressionEquations.size();
    state.notSolvableFromEquationsVars = new HashSet<>(myNotSolvableFromEquationsVars.keySet());
  }

  @Override
  public void loadState(TypecheckerState state) {
    myEquations = new ArrayList<>(state.equations);
    if (myLevelVariables.size() > state.numberOfLevelVariables) {
      myLevelVariables.subList(state.numberOfLevelVariables, myLevelVariables.size()).clear();
    }
    if (myLevelEquations.size() > state.numberOfLevelEquations) {
      myLevelEquations.subList(state.numberOfLevelEquations, myLevelEquations.size()).clear();
    }
    if (myDeferredMaxLevelEquations.size() > state.numberOfDeferredMaxLevelEquations) {
      myDeferredMaxLevelEquations.subList(state.numberOfDeferredMaxLevelEquations, myDeferredMaxLevelEquations.size()).clear();
    }
    if (mySortExpressionEquations.size() > state.numberOfSortExpressionEquations) {
      mySortExpressionEquations.subList(state.numberOfSortExpressionEquations, mySortExpressionEquations.size()).clear();
    }
    myNotSolvableFromEquationsVars.keySet().retainAll(state.notSolvableFromEquationsVars);
  }

  private boolean solveEquationEq() {
    List<Pair<InferenceVariable, Expression>> solved = null;
    for (Iterator<Equation> iterator = myEquations.iterator(); iterator.hasNext(); ) {
      Equation equation = iterator.next();
      if (equation.cmp == CMP.EQ) {
        InferenceVariable var1 = equation.expr1.getInferenceVariable();
        InferenceVariable var2 = equation.expr2.getInferenceVariable();
        if (var1 == null && var2 != null && var2.isSolvableFromEquations() || var2 == null && var1 != null && var1.isSolvableFromEquations()) {
          iterator.remove();
          if (solved == null) {
            solved = new ArrayList<>();
          }
          solved.add(new Pair<>(var1 != null ? var1 : var2, var1 != null ? equation.expr2 : equation.expr1));
        }
      }
    }

    if (solved != null) {
      for (Pair<InferenceVariable, Expression> pair : solved) {
        solve(pair.proj1, pair.proj2, false);
      }
      return true;
    } else {
      return false;
    }
  }

  // If cmp == LE, then solve lower bounds; if cmp == GE, solve upper bounds.
  private boolean solveClassCalls(CMP cmp) {
    boolean solved = false;
    boolean allOK = true;

    boolean hasBound = false;
    Map<InferenceVariable,Set<Wrapper>> bounds = new HashMap<>();
    List<Equation> solvedEquations = new ArrayList<>();
    for (Iterator<Equation> iterator = myEquations.iterator(); iterator.hasNext(); ) {
      Equation equation = iterator.next();
      Expression lower = equation.getLowerBound().getUnderlyingExpression();
      Expression upper = equation.getUpperBound().getUnderlyingExpression();
      boolean lowerSolved = lower instanceof ClassCallExpression || lower instanceof UniverseExpression;
      boolean upperSolved = upper instanceof ClassCallExpression || upper instanceof UniverseExpression;
      if (lowerSolved && upperSolved) {
        solvedEquations.add(new Equation(lower, upper, UniverseExpression.OMEGA, equation.cmp == CMP.EQ ? CMP.EQ : CMP.LE, equation.sourceNode));
        iterator.remove();
        solved = true;
        continue;
      }

      if (equation.cmp == CMP.EQ) {
        InferenceVariable var1 = equation.expr1.getInferenceVariable();
        InferenceVariable var2 = equation.expr2.getInferenceVariable();
        if (var1 != null && var2 != null && var1.isSolvableFromEquations() && var2.isSolvableFromEquations()) {
          bounds.computeIfAbsent(var1, k -> new LinkedHashSet<>()).add(new Wrapper(equation.expr2.getUnderlyingExpression()));
          bounds.computeIfAbsent(var2, k -> new LinkedHashSet<>()).add(new Wrapper(equation.expr1.getUnderlyingExpression()));
        }
        continue;
      }

      InferenceVariable var = (cmp == CMP.LE ? upper : lower).getInferenceVariable();
      InferenceVariable otherVar = (cmp == CMP.LE ? lower : upper).getInferenceVariable();
      if (var != null && var.isSolvableFromEquations()) {
        boolean isSolved = cmp == CMP.LE ? lowerSolved : upperSolved;
        if (isSolved || otherVar != null && otherVar.isSolvableFromEquations()) {
          bounds.computeIfAbsent(var, k -> new LinkedHashSet<>()).add(new Wrapper(cmp == CMP.LE ? lower : upper));
          if (isSolved) {
            hasBound = true;
            iterator.remove();
          }
        }
      }
    }

    for (Equation equation : solvedEquations) {
      if (!CompareVisitor.compare(this, equation.cmp, equation.expr1, equation.expr2, equation.type, equation.sourceNode)) {
        allOK = false;
        myVisitor.getErrorReporter().report(new SolveEquationsError(myVisitor.getExpressionPrettifier(), Collections.singletonList(equation), equation.sourceNode));
      }
    }

    if (!hasBound) {
      return allOK && solved;
    }

    // @bounds consists of entries (@v,@list) such that every expression @e in @list is either a classCall/universe or an inference variable and @e `cmp` @v.
    // The result of @calculateClosure is the transitive closure of @bounds.
    List<Pair<InferenceVariable,List<Expression>>> closure = calculateClosure(bounds);

    List<Pair<InferenceVariable,List<UniverseExpression>>> universeClosure = new ArrayList<>();
    List<Pair<InferenceVariable,List<ClassCallExpression>>> classCallClosure = new ArrayList<>();
    for (Pair<InferenceVariable, List<Expression>> pair : closure) {
      List<UniverseExpression> universeBounds = new ArrayList<>(pair.proj2.size());
      List<ClassCallExpression> classCallBounds = new ArrayList<>(pair.proj2.size());
      for (Expression bound : pair.proj2) {
        if (bound instanceof UniverseExpression universe) {
          universeBounds.add(universe);
        } else if (bound instanceof ClassCallExpression classCall) {
          classCallBounds.add(classCall);
        }
      }
      if (universeBounds.size() == pair.proj2.size()) {
        universeClosure.add(new Pair<>(pair.proj1, universeBounds));
      } else if (classCallBounds.size() == pair.proj2.size()) {
        classCallClosure.add(new Pair<>(pair.proj1, classCallBounds));
      } else {
        reportBoundsError(pair.proj1, pair.proj2, cmp);
      }
    }

    if (!universeClosure.isEmpty()) {
      solveUniverseBounds(universeClosure, cmp);
      solved = true;
    }

    return (solveClassCallBounds(classCallClosure, cmp, true) || solved) && allOK;
  }

  private ClassDefinition checkClasses(InferenceVariable var, List<ClassCallExpression> bounds, CMP cmp) {
    ClassDefinition classDef = bounds.getFirst().getDefinition();
    for (ClassCallExpression classCall : bounds) {
      if (cmp == CMP.LE) {
        if (!classCall.getDefinition().isSubClassOf(classDef)) {
          if (classDef.isSubClassOf(classCall.getDefinition())) {
            classDef = classCall.getDefinition();
          } else {
            reportBoundsError(var, bounds, cmp);
            return null;
          }
        }
      } else {
        if (classDef != classCall.getDefinition()) {
          reportBoundsError(var, bounds, cmp);
          return null;
        }
      }
    }

    return classDef;
  }

  private void reportBoundsError(InferenceVariable var, List<? extends Expression> bounds, CMP cmp) {
    List<Equation> equations = new ArrayList<>();
    Expression infRefExpr = new InferenceReferenceExpression(var, null);
    for (Expression bound : bounds) {
      equations.add(cmp == CMP.GE ? new Equation(infRefExpr, bound, UniverseExpression.OMEGA, CMP.LE, var.getSourceNode()) : new Equation(bound, infRefExpr, UniverseExpression.OMEGA, CMP.LE, var.getSourceNode()));
    }
    myVisitor.getErrorReporter().report(new SolveEquationsError(myVisitor.getExpressionPrettifier(), equations, var.getSourceNode()));
  }

  private static class Wrapper {
    Expression expression;

    Wrapper(Expression expression) {
      this.expression = expression;
    }
  }

  private List<Pair<InferenceVariable,List<Expression>>> calculateClosure(Map<InferenceVariable,Set<Wrapper>> bounds) {
    List<Pair<InferenceVariable,List<Expression>>> result = new ArrayList<>(bounds.size());
    for (Map.Entry<InferenceVariable, Set<Wrapper>> entry : bounds.entrySet()) {
      Set<Wrapper> varResult = new HashSet<>();
      calculateBoundsOfVariable(entry.getKey(), varResult, bounds, new HashSet<>());
      if (!varResult.isEmpty()) {
        List<Expression> list = new ArrayList<>(varResult.size());
        for (Wrapper wrapper : varResult) {
          list.add(wrapper.expression);
        }
        result.add(new Pair<>(entry.getKey(), list));
      }
    }
    return result;
  }

  private void calculateBoundsOfVariable(InferenceVariable variable, Set<Wrapper> result, Map<InferenceVariable,Set<Wrapper>> bounds, Set<InferenceVariable> visited) {
    if (!visited.add(variable)) {
      return;
    }

    Set<Wrapper> varBounds = bounds.get(variable);
    if (varBounds == null) {
      return;
    }

    for (Wrapper wrapper : varBounds) {
      if (wrapper.expression instanceof ClassCallExpression || wrapper.expression instanceof UniverseExpression) {
        result.add(wrapper);
      } else {
        InferenceVariable var = wrapper.expression.getInferenceVariable();
        if (var != null && var.isSolvableFromEquations()) {
          calculateBoundsOfVariable(var, result, bounds, visited);
        }
      }
    }
  }

  @Override
  public boolean solve(InferenceVariable var, Expression expr) {
    return solve(var, expr, false, false, false, false) == SolveResult.SOLVED;
  }

  @Override
  public void solveEquationsFor(InferenceVariable var) {
    List<Equation> related = new ArrayList<>();
    List<Equation> rest = new ArrayList<>();
    for (Equation eq : myEquations) {
      InferenceVariable v1 = eq.expr1.getInferenceVariable();
      InferenceVariable v2 = eq.expr2.getInferenceVariable();
      if (v1 == var || v2 == var) {
        related.add(eq);
      } else {
        rest.add(eq);
      }
    }
    if (related.isEmpty()) return;

    myEquations = related;
    try {
      for (Equation equation : myEquations) {
        equation.expr1 = equation.expr1.normalize(NormalizationMode.WHNF);
        equation.expr2 = equation.expr2.normalize(NormalizationMode.WHNF);
      }
      while (!myEquations.isEmpty()) {
        if (!solveEquationEq()) break;
      }
      while (!myEquations.isEmpty()) {
        if (!solveClassCalls(CMP.LE) && !solveClassCalls(CMP.GE)) break;
      }
    } finally {
      rest.addAll(myEquations);
      myEquations = rest;
    }
  }

  @Override
  public void solveLowerBounds(InferenceVariable var) {
    List<Equation> equations = new ArrayList<>();
    for (Iterator<Equation> iterator = myEquations.iterator(); iterator.hasNext(); ) {
      Equation equation = iterator.next();
      Expression varExpr = equation.cmp == CMP.LE ? equation.expr2 : equation.expr1;
      if (varExpr instanceof InferenceReferenceExpression && ((InferenceReferenceExpression) varExpr).getVariable() == var) {
        Expression other = (equation.cmp == CMP.LE ? equation.expr1 : equation.expr2).normalize(NormalizationMode.WHNF);
        if (other instanceof ClassCallExpression) {
          if (equation.cmp == CMP.LE) {
            equation.expr1 = other;
          } else {
            equation.expr2 = other;
          }
        } else {
          myEquations.addAll(equations);
          return;
        }
        equations.add(equation);
        iterator.remove();
      }
    }

    if (equations.isEmpty()) return;
    List<ClassCallExpression> bounds = new ArrayList<>(equations.size());
    for (Equation equation : equations) {
      if (equation.expr1 instanceof ClassCallExpression) {
        bounds.add((ClassCallExpression) equation.expr1);
      } else if (equation.expr2 instanceof ClassCallExpression) {
        bounds.add((ClassCallExpression) equation.expr2);
      }
    }
    solveClassCallBounds(Collections.singletonList(new Pair<>(var, bounds)), CMP.LE, false);
  }

  private void solveUniverseBounds(List<Pair<InferenceVariable, List<UniverseExpression>>> list, CMP cmp) {
    for (Pair<InferenceVariable, List<UniverseExpression>> pair : list) {
      SortExpression solution;
      if (cmp == CMP.GE) {
        solution = new SortExpression.Const(Sort.PROP);
      } else {
        List<SortExpression> sorts = new ArrayList<>(pair.proj2.size());
        for (UniverseExpression universe : pair.proj2) {
          sorts.add(universe.getSortExpression());
        }
        solution = SortExpression.makeMax(sorts);
      }
      solve(pair.proj1, new UniverseExpression(solution), true);
    }
  }

  // The level of the sort that a field implementation belongs to, or null if it isn't a (finite) sort.
  private static Level implementationLevel(Expression impl) {
    Expression type = impl.getType().normalize(NormalizationMode.WHNF);
    while (type instanceof PiExpression piExpr) {
      type = piExpr.getCodomain().normalize(NormalizationMode.WHNF);
    }
    Sort sort = type.toSort();
    return sort == null ? null : sort.getPLevel();
  }

  // Field {@code field} was implemented in {@code minImpl}'s class call, but that implementation
  // was dropped while merging with {@code bounds}. If it is still implemented with a finite sort
  // in every bound, return the join of all the levels so the caller can specify it as a level
  // argument of the solution instead of leaving the field completely unbounded.
  private static Level droppedFieldLevel(Expression minImpl, ClassField field, List<ClassCallExpression> bounds) {
    Level level = implementationLevel(minImpl);
    if (level == null || level.isInfinity()) {
      return null;
    }
    for (ClassCallExpression bound : bounds) {
      Expression boundImpl = bound.getAbsImplementationHere(field);
      Level boundLevel = boundImpl == null ? null : implementationLevel(boundImpl);
      if (boundLevel == null || boundLevel.isInfinity()) {
        return null;
      }
      level = level.max(boundLevel);
    }
    return level;
  }

  private boolean solveClassCallBounds(List<Pair<InferenceVariable, List<ClassCallExpression>>> list, CMP cmp, boolean useWrapper) {
    boolean allOK = true;
    boolean solved = false;

    loop:
    for (Pair<InferenceVariable, List<ClassCallExpression>> pair : list) {
      if (pair.proj2.size() == 1) {
        solve(pair.proj1, pair.proj2.getFirst(), cmp == CMP.LE);
        solved = true;
        continue;
      }

      ClassDefinition classDef = checkClasses(pair.proj1, pair.proj2, cmp);
      if (classDef == null) {
        allOK = false;
        continue;
      }

      ClassCallExpression solution;
      if (cmp == CMP.LE) {
        Equations wrapper = useWrapper ? new LevelEquationsWrapper(this) : this;

        int minIndex = 0;
        int minValue = Integer.MAX_VALUE;
        for (int i = 0; i < pair.proj2.size(); i++) {
          ClassCallExpression classCall = pair.proj2.get(i);
          if (classCall.getDefinition() == classDef && classCall.getImplementedHere().size() < minValue) {
            minIndex = i;
            minValue = classCall.getImplementedHere().size();
          }
        }

        ClassCallExpression minClassCall = pair.proj2.get(minIndex);
        pair.proj2.remove(minIndex);

        Map<ClassField, Expression> implementations = new LinkedHashMap<>();
        solution = new ClassCallExpression(classDef, minClassCall.getLevels(), implementations);
        ReferenceExpression thisExpr = new ReferenceExpression(solution.getThisBinding());

        for (Map.Entry<ClassField, Expression> entry : minClassCall.getImplementedHere().entrySet()) {
          implementations.put(entry.getKey(), entry.getValue().subst(minClassCall.getThisBinding(), thisExpr));
        }

        for (ClassCallExpression bound : pair.proj2) {
          for (Iterator<Map.Entry<ClassField, Expression>> iterator = implementations.entrySet().iterator(); iterator.hasNext(); ) {
            Map.Entry<ClassField, Expression> entry = iterator.next();
            boolean remove = !entry.getKey().isProperty();
            if (remove) {
              Expression other = bound.getAbsImplementationHere(entry.getKey());
              if (other != null) {
                Expression expr = entry.getValue().subst(solution.getThisBinding(), new ReferenceExpression(bound.getThisBinding())).normalize(NormalizationMode.WHNF);
                other = other.normalize(NormalizationMode.WHNF);
                if (expr instanceof InferenceReferenceExpression infRef) {
                  remove = !solve(infRef.getVariable(), other);
                } else if (other instanceof InferenceReferenceExpression infRef) {
                  remove = !solve(infRef.getVariable(), expr);
                } else {
                  Expression type = expr.getType();
                  CompareVisitor cmpVisitor = new CompareVisitor(wrapper, CMP.EQ, pair.proj1.getSourceNode());
                  remove = !cmpVisitor.compare(type, other.getType(), UniverseExpression.OMEGA, false) || !cmpVisitor.normalizedCompare(expr, other, type, true);
                }
              }
            }
            if (remove) {
              iterator.remove();
            }
          }
        }

        if (classDef == Prelude.DEP_ARRAY) {
          if (!implementations.containsKey(Prelude.ARRAY_ELEMENTS_TYPE)) {
            Expression expr = minClassCall.getAbsImplementationHere(Prelude.ARRAY_ELEMENTS_TYPE);
            if (expr != null) {
              expr = expr.removeConstLam();
            }
            if (expr != null) {
              boolean ok = true;
              for (ClassCallExpression bound : pair.proj2) {
                Expression other = bound.getAbsImplementationHere(Prelude.ARRAY_ELEMENTS_TYPE);
                if (other != null) {
                  other = other.removeConstLam();
                }
                if (other != null) {
                  Expression type = expr.getType();
                  CompareVisitor cmpVisitor = new CompareVisitor(wrapper, CMP.EQ, pair.proj1.getSourceNode());
                  if (!(cmpVisitor.compare(type, other.getType(), UniverseExpression.OMEGA, false) && cmpVisitor.normalizedCompare(expr, other, type, true))) {
                    ok = false;
                    break;
                  }
                }
              }
              if (ok) {
                implementations.put(Prelude.ARRAY_ELEMENTS_TYPE, new LamExpression(new TypedSingleDependentLink(true, null, ExpressionFactory.Fin(ExpressionFactory.FieldCall(Prelude.ARRAY_LENGTH, new ReferenceExpression(solution.getThisBinding())))), expr));
              }
            }
          }
        } else {
          solution.removeDependencies(minClassCall.getImplementedHere().keySet());
        }

        if (implementations.size() < minClassCall.getImplementedHere().size()) {
          List<Level> newLevels = new ArrayList<>(minClassCall.getLevels().toList().subList(0, Math.min(classDef.getLevelParameters().size(), minClassCall.getLevels().size())));
          for (ClassField field : classDef.getOverridableInfiniteFields(implementations.keySet())) {
            Expression minImpl = minClassCall.getAbsImplementationHere(field);
            Level level = minImpl != null ? droppedFieldLevel(minImpl, field, pair.proj2) : minClassCall.getFieldLevelOverride(field);
            if (level == null) {
              break;
            }
            newLevels.add(level);
          }
          solution.setLevels(new ListLevels(newLevels));
        }

        for (ClassCallExpression lowerBound : pair.proj2) {
          if (!new CompareVisitor(this, CMP.LE, pair.proj1.getSourceNode()).compareLevels(lowerBound, solution)) {
            reportBoundsError(pair.proj1, pair.proj2, CMP.GE);
            allOK = false;
            continue loop;
          }
        }
      } else {
        solution = pair.proj2.getFirst();
        Map<ClassField, Expression> map = solution.getImplementedHere();
        for (int i = 1; i < pair.proj2.size(); i++) {
          Map<ClassField, Expression> otherMap = pair.proj2.get(i).getImplementedHere();
          if (map.size() != otherMap.size()) {
            boolean ok = true;
            for (ClassField field : map.keySet()) {
              if (!field.isProperty() && !otherMap.containsKey(field)) {
                ok = false;
                break;
              }
            }
            for (ClassField field : otherMap.keySet()) {
              if (!field.isProperty() && !map.containsKey(field)) {
                ok = false;
                break;
              }
            }
            if (!ok) {
              reportBoundsError(pair.proj1, pair.proj2, CMP.LE);
              allOK = false;
              continue loop;
            }
          }

          for (Map.Entry<ClassField, Expression> entry : map.entrySet()) {
            if (entry.getKey().isProperty()) continue;
            Expression other = otherMap.get(entry.getKey());
            if (other == null || !CompareVisitor.compare(this, CMP.EQ, entry.getValue(), other, solution.getFieldType(entry.getKey()), pair.proj1.getSourceNode())) {
              reportBoundsError(pair.proj1, pair.proj2, CMP.LE);
              allOK = false;
              continue loop;
            }
          }
        }
      }

      solve(pair.proj1, solution, cmp == CMP.LE);
      solved = true;
    }
    return allOK && solved;
  }

  private enum SolveResult { SOLVED, NOT_SOLVED, ERROR }

  private SolveResult solve(InferenceVariable var, Expression expr, boolean isLowerBound) {
    return solve(var, expr, isLowerBound, false, false, true);
  }

  /**
   * The domains of \Pi-types may depend on covariant variables only in parameter types.
   * Since solutions of inference variables are not typechecked, we check that they do not violate this restriction.
   * Such a \Pi-type can occur only on the top level of a solution.
   */
  private void checkCatDomains(Expression solution, InferenceVariable var) {
    Expression expr = solution.getUnderlyingExpression();
    while (expr instanceof PiExpression piExpr) {
      for (SingleDependentLink param = piExpr.getParameters(); param.hasNext(); param = param.getNext()) {
        if (param instanceof TypedSingleDependentLink) {
          myVisitor.checkCatDomain(param.getType(), var.getSourceNode());
        }
      }
      expr = piExpr.getCodomain().getUnderlyingExpression();
    }
  }

  private SolveResult solve(InferenceVariable var, Expression expr, boolean isLowerBound, boolean trySolve, boolean trySolve2, boolean fromEquations) {
    assert !fromEquations || var.isSolvableFromEquations();
    if (var.isSolved()) {
      return SolveResult.NOT_SOLVED;
    }

    if (expr.getInferenceVariable() == var) {
      return SolveResult.SOLVED;
    }

    if (fromEquations && expr.findBinding(var)) {
      return inferenceError(var, expr);
    }

    // If the type of an unsolved variable of the solution depends on var, then the solution would make the type of this variable cyclic.
    // This can happen, for example, if ?n is solved as `len ?v` and ?v as `?V t`, where `?V : Mat k ?n`.
    if (fromEquations && hasDependentVariable(expr, var)) {
      return trySolve2 ? SolveResult.NOT_SOLVED : inferenceError(var, expr);
    }

    Expression expectedType = var.getType().normalize(NormalizationMode.WHNF).replaceInferenceVariable();
    Expression result = ElimBindingVisitor.keepBindings(expr, var.getBounds(), isLowerBound);

    if (result != null && !var.canBeInfinite() && result.getLamParameters(null).isInfinityLevel()) {
      return inferenceError(var, expr);
    }

    // boolean ok = true;
    Expression actualType;
    if (result == null) {
      actualType = null;
    } else {
      if (result instanceof IntegerExpression) {
        DataCallExpression dataCall = expectedType.cast(DataCallExpression.class);
        actualType = dataCall != null && dataCall.getDefinition() == Prelude.FIN ? result.getType() : Nat();
      } else {
        actualType = result.getType().normalize(NormalizationMode.WHNF);
        if (trySolve2 && actualType instanceof ErrorExpression && actualType.isError() && result.getStuckInferenceVariable() != null) {
          return SolveResult.NOT_SOLVED;
        }
        if (actualType instanceof ClassCallExpression actualClassCall && expectedType instanceof ClassCallExpression expectedClassCall) {
          /* I don't know if this is necessary or not
          if (var.compareClassCallsExactly()) {
            if (!expectedClassCall.getLevels().compare(actualClassCall.getLevels(expectedClassCall.getDefinition()), CMP.GE, this, var.getSourceNode())) {
              ok = false;
            }
          } */
          // if (ok) {
            for (ClassField field : actualClassCall.getDefinition().getNotImplementedFields()) {
              if (!actualClassCall.isImplementedHere(field) && (expectedClassCall.isImplemented(field) || var.isFieldImplemented(field))) {
                result = new NewExpression(result, actualClassCall);
                actualType = result.getType();
                break;
              }
            }
          // }
        }
      }
    }
    if (actualType == null) {
      return trySolve2 ? SolveResult.NOT_SOLVED : inferenceError(var, expr);
    }

    boolean typeOK = new CompareVisitor(this, CMP.LE, var.getSourceNode()).normalizedCompare(actualType, expectedType, UniverseExpression.OMEGA, false);
    // If the solution is stuck on an unsolved variable, its type may become precise enough later.
    // For example, if ?S : CRing and ?f : RingHom R ?S, then the equation ?S = Cod {?f} has a solution of type Ring, but ?S can be solved from other equations.
    if (!typeOK && fromEquations && result.getStuckInferenceVariable() != null) {
      return SolveResult.NOT_SOLVED;
    }
    if (typeOK) {
      if (var.isSolved()) {
        if (!new CompareVisitor(this, CMP.EQ, var.getSourceNode()).compare(var.getSolution(), result, expectedType, true)) {
          myVisitor.getErrorReporter().report(new SolveEquationError(myVisitor.getExpressionPrettifier(), var.getSolution(), result, var.getSourceNode()));
        }
      } else {
        checkCatDomains(result, var);
        var.solve(myVisitor, OfTypeExpression.make(result, actualType, expectedType));
      }
      return SolveResult.SOLVED;
    } else {
      if (trySolve) {
        return SolveResult.NOT_SOLVED;
      } else {
        LocalError error = var.getErrorMismatch(expectedType, actualType, expr);
        myVisitor.getErrorReporter().report(error);
        var.solve(myVisitor, new ErrorExpression(result, error));
        return SolveResult.ERROR;
      }
    }
  }

  /**
   * Checks if {@code expr} contains an unsolved inference variable whose type depends on {@code var}, possibly through types of other such variables.
   */
  private static boolean hasDependentVariable(Expression expr, InferenceVariable var) {
    Set<InferenceVariable> visited = new HashSet<>();
    Deque<Expression> toCheck = new ArrayDeque<>();
    toCheck.add(expr);
    while (!toCheck.isEmpty()) {
      List<InferenceVariable> found = new ArrayList<>();
      toCheck.pop().accept(new SearchVisitor<Void>() {
        @Override
        public Boolean visitInferenceReference(InferenceReferenceExpression expression, Void param) {
          if (expression.getSubstExpression() == null) {
            InferenceVariable variable = expression.getVariable();
            if (variable != null && variable != var && visited.add(variable)) {
              found.add(variable);
            }
            return false;
          }
          return super.visitInferenceReference(expression, param);
        }
      }, null);
      for (InferenceVariable variable : found) {
        Expression type = variable.getType();
        if (type == null) continue;
        if (type.findBinding(var)) {
          return true;
        }
        toCheck.add(type);
      }
    }
    return false;
  }

  private SolveResult inferenceError(InferenceVariable var, Expression expr) {
    LocalError error = var.getErrorInfer(expr);
    myVisitor.getErrorReporter().report(error);
    var.solve(myVisitor, new ErrorExpression(error));
    return SolveResult.ERROR;
  }
}
