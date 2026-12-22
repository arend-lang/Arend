package org.arend.core.expr.visitor;

import org.arend.core.context.binding.Binding;
import org.arend.core.context.binding.EvaluatingBinding;
import org.arend.core.context.binding.PersistentEvaluatingBinding;
import org.arend.core.context.binding.inference.MetaInferenceVariable;
import org.arend.core.context.param.DependentLink;
import org.arend.core.definition.ClassField;
import org.arend.core.elimtree.Body;
import org.arend.core.elimtree.ElimBody;
import org.arend.core.elimtree.ElimClause;
import org.arend.core.elimtree.IntervalElim;
import org.arend.core.expr.*;
import org.arend.core.expr.let.HaveClause;
import org.arend.core.expr.let.LetClause;
import org.arend.core.expr.let.TypedHaveClause;
import org.arend.core.expr.let.TypedLetClause;
import org.arend.core.pattern.Pattern;
import org.arend.core.sort.Sort;
import org.arend.core.sort.SortExpression;
import org.arend.ext.error.ErrorReporter;
import org.arend.ext.error.ListErrorReporter;
import org.arend.ext.error.LocalError;
import org.arend.prelude.Prelude;

import java.util.*;

/**
 * Removes references to solved inference variables from expressions.
 * <p>
 * Expressions are modified in place, but an expression is modified only if something in it actually changes, and an expression that does not change is returned as is.
 * This is essential since an expression can share subexpressions with other definitions, which may be used in other threads.
 * Such subexpressions are already stripped, so they are never modified.
 */
public class StripVisitor implements ExpressionVisitor<Void, Expression> {
  private final Set<EvaluatingBinding> myBoundEvaluatingBindings;
  private ErrorReporter myErrorReporter;
  private boolean myEvaluateBindings;

  public StripVisitor() {
    this(null);
  }

  public StripVisitor(ErrorReporter errorReporter) {
    this(errorReporter, true);
  }

  public StripVisitor(ErrorReporter errorReporter, boolean evaluateBindings) {
    this(new HashSet<>(), errorReporter, evaluateBindings);
  }

  private StripVisitor(Set<EvaluatingBinding> boundEvaluatingBindings, ErrorReporter errorReporter, boolean evaluateBindings) {
    myBoundEvaluatingBindings = boundEvaluatingBindings;
    myErrorReporter = errorReporter;
    myEvaluateBindings = evaluateBindings;
  }

  public void setErrorReporter(ErrorReporter errorReporter) {
    myErrorReporter = errorReporter;
  }

  public void setEvaluateBindings(boolean evaluateBindings) {
    myEvaluateBindings = evaluateBindings;
  }

  private static boolean isSame(List<? extends Expression> list1, List<? extends Expression> list2) {
    if (list1.size() != list2.size()) {
      return false;
    }
    for (int i = 0; i < list1.size(); i++) {
      if (list1.get(i) != list2.get(i)) {
        return false;
      }
    }
    return true;
  }

  private void visitArgument(List<Expression> args, int index) {
    Expression arg = args.get(index);
    Expression newArg = arg.accept(this, null);
    if (newArg != arg) {
      args.set(index, newArg);
    }
  }

  private void visitArguments(List<Expression> args) {
    for (int i = 0; i < args.size(); i++) {
      visitArgument(args, i);
    }
  }

  @Override
  public Expression visitApp(AppExpression expr, Void params) {
    Expression result = AppExpression.make(expr.getFunction().accept(this, null), expr.getArgument().accept(this, null), expr.isExplicit());
    return result instanceof AppExpression app && app.getFunction() == expr.getFunction() && app.getArgument() == expr.getArgument() ? expr : result;
  }

  @Override
  public Expression visitFunCall(FunCallExpression expr, Void params) {
    List<Expression> args = new ArrayList<>(expr.getDefCallArguments().size());
    for (Expression arg : expr.getDefCallArguments()) {
      args.add(arg.accept(this, null));
    }
    Expression result = FunCallExpression.make(expr.getDefinition(), expr.getLevels(), args);
    return result instanceof FunCallExpression funCall && isSame(funCall.getDefCallArguments(), expr.getDefCallArguments()) ? expr : result;
  }

  @Override
  public Expression visitConCall(ConCallExpression expr, Void params) {
    Expression it = expr;
    if (expr.getDefinition() == Prelude.SUC) {
      int n = 0;
      do {
        n++;
        List<Expression> args = ((ConCallExpression) it).getDefCallArguments();
        visitArgument(args, 0);
        it = args.getFirst();
      } while (it instanceof ConCallExpression && ((ConCallExpression) it).getDefinition() == Prelude.SUC);

      return it instanceof IntegerExpression ? ((IntegerExpression) it).plus(n) : expr;
    }

    List<Expression> args;
    int recursiveParam;
    do {
      ConCallExpression conCall = (ConCallExpression) it;
      visitArguments(conCall.getDataTypeArguments());

      args = conCall.getDefCallArguments();
      recursiveParam = conCall.getDefinition().getRecursiveParameter();
      if (recursiveParam < 0) {
        visitArguments(args);
        return expr;
      }

      for (int i = 0; i < args.size(); i++) {
        if (i != recursiveParam) {
          visitArgument(args, i);
        }
      }

      it = args.get(recursiveParam);
    } while (it instanceof ConCallExpression);

    visitArgument(args, recursiveParam);
    return expr;
  }

  @Override
  public DataCallExpression visitDataCall(DataCallExpression expr, Void params) {
    visitArguments(expr.getDefCallArguments());
    return expr;
  }

  @Override
  public Expression visitFieldCall(FieldCallExpression expr, Void params) {
    if (!expr.getDefinition().isProperty()) {
      NewExpression newExpr = expr.getArgument().cast(NewExpression.class);
      if (newExpr != null) {
        return newExpr.getImplementation(expr.getDefinition()).accept(this, null);
      }
    }
    Expression result = FieldCallExpression.make(expr.getDefinition(), expr.getArgument().accept(this, null), false);
    return result instanceof FieldCallExpression fieldCall && fieldCall.getDefinition() == expr.getDefinition() && fieldCall.getArgument() == expr.getArgument() ? expr : result;
  }

  @Override
  public ClassCallExpression visitClassCall(ClassCallExpression expr, Void params) {
    for (Map.Entry<ClassField, Expression> entry : expr.getImplementedHere().entrySet()) {
      Expression impl = entry.getValue().accept(this, null);
      if (impl != entry.getValue()) {
        entry.setValue(impl);
      }
    }
    return expr;
  }

  @Override
  public Expression visitReference(ReferenceExpression expr, Void params) {
    Binding binding = expr.getBinding();
    if (binding instanceof EvaluatingBinding && myEvaluateBindings && !myBoundEvaluatingBindings.contains(binding)) {
      if (binding instanceof PersistentEvaluatingBinding evaluating) {
        Expression expression = evaluating.getExpression().accept(this, null);
        if (expression != evaluating.getExpression()) {
          evaluating.setExpression(expression);
        }
        myBoundEvaluatingBindings.add(evaluating);
        return expr;
      }
      return ((EvaluatingBinding) binding).getExpression().accept(this, null);
    }
    return expr;
  }

  @Override
  public Expression visitInferenceReference(InferenceReferenceExpression expr, Void params) {
    if (expr.getSubstExpression() == null) {
      if (myErrorReporter == null || expr.getVariable() instanceof MetaInferenceVariable) {
        return expr;
      } else {
        LocalError error = expr.getVariable().getErrorInfer();
        myErrorReporter.report(error);
        Expression result = new ErrorExpression(error);
        expr.setSubstExpression(result);
        return result;
      }
    } else {
      return expr.getSubstExpression().accept(this, null);
    }
  }

  @Override
  public Expression visitSubst(SubstExpression expr, Void params) {
    if (expr.isMetaInferenceVariable()) {
      for (Map.Entry<Binding, Expression> entry : expr.getSubstitution().getEntries()) {
        Expression value = entry.getValue().accept(this, null);
        if (value != entry.getValue()) {
          entry.setValue(value);
        }
      }
      return expr;
    } else {
      return expr.getSubstExpression().accept(this, null);
    }
  }

  public void visitParameters(DependentLink link) {
    for (; link.hasNext(); link = link.getNext()) {
      DependentLink link1 = link.getNextTyped(null);
      Expression type = link1.getType().accept(this, null);
      if (type != link1.getType()) {
        link1.setType(type);
      }
    }
  }

  @Override
  public LamExpression visitLam(LamExpression expr, Void params) {
    visitParameters(expr.getParameters());
    Expression body = expr.getBody().accept(this, null);
    return body == expr.getBody() ? expr : new LamExpression(expr.getParameters(), body);
  }

  @Override
  public PiExpression visitPi(PiExpression expr, Void params) {
    visitParameters(expr.getParameters());
    Expression codomain = expr.getCodomain().accept(this, null);
    return codomain == expr.getCodomain() ? expr : new PiExpression(expr.getParameters(), codomain);
  }

  @Override
  public SigmaExpression visitSigma(SigmaExpression expr, Void params) {
    visitParameters(expr.getParameters());
    return expr;
  }

  private SortExpression visitSort(SortExpression sort) {
    return switch (sort) {
      case SortExpression.Const aConst -> aConst;
      case SortExpression.Var var -> var;
      case SortExpression.RecursiveData var -> var;
      case SortExpression.InfVar infVar -> {
        infVar.withInfLevel();
        SortExpression simplified = infVar.simplify();
        if (simplified instanceof SortExpression.InfVar infVar1) {
          myErrorReporter.report(infVar1.getVariable().getErrorInfer());
          yield new SortExpression.Const(Sort.INFINITY);
        } else {
          yield visitSort(simplified);
        }
      }
      case SortExpression.Max max -> {
        List<SortExpression> result = new ArrayList<>(max.getSorts().size());
        for (SortExpression aSort : max.getSorts()) {
          result.add(visitSort(aSort));
        }
        yield max.makeSame(result);
      }
      case SortExpression.Pi pi -> pi.makeSame(visitSort(pi.getDomain()), visitSort(pi.getCodomain()));
      case SortExpression.Prev prev -> prev.makeSame(visitSort(prev.getSort()));
      case SortExpression.Succ succ -> succ.makeSame(visitSort(succ.getSort()));
    };
  }

  @Override
  public UniverseExpression visitUniverse(UniverseExpression expr, Void params) {
    SortExpression sort = visitSort(expr.getSortExpression());
    return sort == expr.getSortExpression() ? expr : new UniverseExpression(sort);
  }

  @Override
  public ErrorExpression visitError(ErrorExpression expr, Void params) {
    if (expr.getExpression() == null) {
      return expr;
    }
    if (expr instanceof GoalErrorExpression) {
      Expression expression = expr.getExpression().accept(new StripVisitor(myBoundEvaluatingBindings, new ListErrorReporter(((GoalErrorExpression) expr).goalError.errors), myEvaluateBindings), null);
      return expression == expr.getExpression() ? expr : expr.replaceExpression(expression);
    } else {
      return new ErrorExpression(null, expr.getGoalName());
    }
  }

  @Override
  public TupleExpression visitTuple(TupleExpression expr, Void params) {
    List<Expression> fields = new ArrayList<>(expr.getFields().size());
    for (Expression field : expr.getFields()) {
      fields.add(field.accept(this, null));
    }
    SigmaExpression sigmaType = visitSigma(expr.getSigmaType(), null);
    return isSame(fields, expr.getFields()) ? expr : new TupleExpression(fields, sigmaType);
  }

  @Override
  public Expression visitProj(ProjExpression expr, Void params) {
    Expression result = ProjExpression.make(expr.getExpression().accept(this, null), expr.getField(), expr.isBoxed());
    return result instanceof ProjExpression proj && proj.getField() == expr.getField() && proj.getExpression() == expr.getExpression() ? expr : result;
  }

  @Override
  public NewExpression visitNew(NewExpression expr, Void params) {
    Expression renew = expr.getRenewExpression() == null ? null : expr.getRenewExpression().accept(this, null);
    ClassCallExpression classCall = visitClassCall(expr.getClassCall(), null);
    return renew == expr.getRenewExpression() && !(renew instanceof NewExpression) ? expr : new NewExpression(renew, classCall);
  }

  @Override
  public LetExpression visitLet(LetExpression expr, Void params) {
    for (HaveClause clause : expr.getClauses()) {
      Expression expression = clause.getExpression().accept(this, null);
      if (expression != clause.getExpression()) {
        clause.setExpression(expression);
      }
      if (clause instanceof TypedLetClause typedClause) {
        if (typedClause.type != null) {
          typedClause.type = null;
        }
      } else if (clause instanceof TypedHaveClause typedClause) {
        if (typedClause.type != null) {
          typedClause.type = null;
        }
      }
      if (clause instanceof LetClause) {
        myBoundEvaluatingBindings.add((LetClause) clause);
      }
    }

    Expression expression = expr.getExpression().accept(this, null);
    LetExpression result = expression == expr.getExpression() ? expr : new LetExpression(expr.isStrict(), expr.getClauses(), expression);
    for (HaveClause clause : expr.getClauses()) {
      if (clause instanceof LetClause) {
        myBoundEvaluatingBindings.remove(clause);
      }
    }
    return result;
  }

  @Override
  public Expression visitCase(CaseExpression expr, Void params) {
    visitArguments(expr.getArguments());
    visitParameters(expr.getParameters());
    visitElimBody(expr.getElimBody());
    Expression resultType = expr.getResultType().accept(this, null);
    Expression resultTypeLevel = expr.getResultTypeLevel() == null ? null : expr.getResultTypeLevel().accept(this, null);
    return resultType == expr.getResultType() && resultTypeLevel == expr.getResultTypeLevel() ? expr : new CaseExpression(expr.isSCase(), expr.getParameters(), resultType, resultTypeLevel, expr.getElimBody(), expr.getArguments());
  }

  private void visitElimBody(ElimBody body) {
    for (ElimClause<Pattern> clause : body.getClauses()) {
      visitParameters(clause.getParameters());
      if (clause.getExpression() != null) {
        Expression expression = clause.getExpression().accept(this, null);
        if (expression != clause.getExpression()) {
          clause.setExpression(expression);
        }
      }
    }
  }

  public Body visitBody(Body body) {
    switch (body) {
      case IntervalElim intervalElim -> {
        List<IntervalElim.CasePair> cases = intervalElim.getCases();
        for (int i = 0; i < cases.size(); i++) {
          IntervalElim.CasePair pair = cases.get(i);
          Expression left = pair.proj1 == null ? null : pair.proj1.accept(this, null);
          Expression right = pair.proj2 == null ? null : pair.proj2.accept(this, null);
          if (left != pair.proj1 || right != pair.proj2) {
            cases.set(i, new IntervalElim.CasePair(left, right, pair.isDirected()));
          }
        }
        if (intervalElim.getOtherwise() != null) {
          visitElimBody(intervalElim.getOtherwise());
        }
      }
      case Expression expression -> {
        return expression.accept(this, null);
      }
      case ElimBody elimBody -> visitElimBody(elimBody);
      case null, default -> {
        assert body == null;
      }
    }
    return body;
  }

  @Override
  public Expression visitOfType(OfTypeExpression expr, Void params) {
    return expr.getExpression().accept(this, null);
  }

  @Override
  public IntegerExpression visitInteger(IntegerExpression expr, Void params) {
    return expr;
  }

  @Override
  public Expression visitTypeConstructor(TypeConstructorExpression expr, Void params) {
    visitArguments(expr.getClauseArguments());
    Expression argument = expr.getArgument().accept(this, null);
    if (argument != expr.getArgument()) {
      expr.setArgument(argument);
    }
    return expr;
  }

  @Override
  public Expression visitTypeDestructor(TypeDestructorExpression expr, Void params) {
    Expression argument = expr.getArgument().accept(this, null);
    return argument == expr.getArgument() ? expr : new TypeDestructorExpression(expr.getDefinition(), argument);
  }

  @Override
  public Expression visitArray(ArrayExpression expr, Void params) {
    List<Expression> elements = new ArrayList<>(expr.getElements());
    elements.replaceAll(expression -> expression.accept(this, null));
    Expression result = ArrayExpression.make(expr.getElementsType().accept(this, null), elements, expr.getTail() == null ? null : expr.getTail().accept(this, null));
    return result instanceof ArrayExpression array && array.getElementsType() == expr.getElementsType() && array.getTail() == expr.getTail() && isSame(array.getElements(), expr.getElements()) ? expr : result;
  }

  @Override
  public Expression visitPath(PathExpression expr, Void params) {
    Expression arg = expr.getArgument().accept(this, null);
    Expression argType = expr.getArgumentType().accept(this, null);
    return arg == expr.getArgument() && argType == expr.getArgumentType() ? expr : new PathExpression(argType, arg, expr.isDirected());
  }

  @Override
  public Expression visitPathType(PathTypeExpression expr, Void params) {
    Expression argumentType = expr.getArgumentType().accept(this, null);
    Expression leftArgument = expr.getLeftArgument().accept(this, null);
    Expression rightArgument = expr.getRightArgument().accept(this, null);
    return argumentType == expr.getArgumentType() && leftArgument == expr.getLeftArgument() && rightArgument == expr.getRightArgument() ? expr : new PathTypeExpression(argumentType, leftArgument, rightArgument, expr.isDirected());
  }

  @Override
  public Expression visitAt(AtExpression expr, Void params) {
    Expression result = AtExpression.make(expr.getPathArgument().accept(this, null), expr.getIntervalArgument().accept(this, null), true, expr.isDirected());
    return result instanceof AtExpression at && at.isDirected() == expr.isDirected() && at.getPathArgument() == expr.getPathArgument() && at.getIntervalArgument() == expr.getIntervalArgument() ? expr : result;
  }

  @Override
  public Expression visitPEval(PEvalExpression expr, Void params) {
    Expression expression = expr.getExpression().accept(this, null);
    return expression == expr.getExpression() ? expr : new PEvalExpression(expression);
  }

  @Override
  public Expression visitBox(BoxExpression expr, Void params) {
    Expression expression = expr.getExpression().accept(this, null);
    Expression type = expr.getType().accept(this, null);
    return expression == expr.getExpression() && type == expr.getType() ? expr : BoxExpression.make(expression, type);
  }
}
