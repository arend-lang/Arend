package org.arend.typechecking.doubleChecker;

import org.arend.core.context.binding.Binding;
import org.arend.core.context.binding.PersistentEvaluatingBinding;
import org.arend.core.context.param.DependentLink;
import org.arend.core.expr.*;
import org.arend.core.expr.let.HaveClause;
import org.arend.core.expr.visitor.VoidExpressionVisitor;

import java.util.*;

/**
 * The expressions that were already double-checked in the current definition, together with their types.
 *
 * <p>Terms share a lot of subterms: for example, implicit arguments of a call often occur in many other arguments.
 * Such a subterm does not have to be checked again if the context still allows it.
 * An expression depends on the context in only two ways: its free variables must be available, and the variables bound in it must not be.
 */
class CheckedExpressions {
  private static class Entry {
    final Expression type;
    Variables variables = null; // Computed only if the expression occurs again

    Entry(Expression type) {
      this.type = type;
    }
  }

  private Map<Expression, Entry> myEntries = new IdentityHashMap<>();

  void clear() {
    myEntries = new IdentityHashMap<>(); // clearing takes time proportional to the capacity, which never decreases
  }

  void add(Expression expr, Expression type) {
    myEntries.put(expr, new Entry(type));
  }

  /** @return the type of the expression, or null if it must be checked. */
  Expression getType(Expression expr, CheckerContext context) {
    Entry entry = myEntries.get(expr);
    if (entry == null) return null;
    if (entry.variables == null) {
      entry.variables = new Variables();
      expr.accept(entry.variables, null);
      entry.variables.finish();
    }
    return entry.variables.areAvailable(context) ? entry.type : null;
  }

  /** Collects the variables of an expression that was already checked. */
  private static class Variables extends VoidExpressionVisitor<Void> {
    private final Set<Binding> myFree = new HashSet<>();
    private final Set<Binding> myBound = new HashSet<>();
    private Set<Expression> myVisited = Collections.newSetFromMap(new IdentityHashMap<>());

    void finish() {
      // The expression was checked when bound variables were not in the context, so all their occurrences are in their scopes
      myFree.removeAll(myBound);
      myVisited = null;
    }

    boolean areAvailable(CheckerContext context) {
      for (Binding binding : myFree) {
        if (!context.contains(binding)) return false;
      }
      for (Binding binding : myBound) {
        if (context.contains(binding)) return false;
      }
      return true;
    }

    @Override
    public Void visitReference(ReferenceExpression expr, Void params) {
      if (expr.getBinding() instanceof PersistentEvaluatingBinding binding) {
        binding.getExpression().accept(this, null);
      } else {
        myFree.add(expr.getBinding());
      }
      return null;
    }

    @Override
    public Void visitDefCall(DefCallExpression expr, Void params) {
      return myVisited.add(expr) ? super.visitDefCall(expr, null) : null;
    }

    @Override
    public Void visitConCall(ConCallExpression expr, Void params) {
      return myVisited.add(expr) ? super.visitConCall(expr, null) : null;
    }

    @Override
    public Void visitClassCall(ClassCallExpression expr, Void params) {
      if (!myVisited.add(expr)) return null;
      myBound.add(expr.getThisBinding());
      expr.getImplementedHere().values().forEach(impl -> impl.accept(this, null));
      return null;
    }

    @Override
    public Void visitLet(LetExpression expr, Void params) {
      for (HaveClause clause : expr.getClauses()) {
        myBound.add(clause);
      }
      return super.visitLet(expr, null);
    }

    @Override
    public void visitParameters(DependentLink link, Void params) {
      for (DependentLink param = link; param.hasNext(); param = param.getNext()) {
        myBound.add(param);
      }
      super.visitParameters(link, null);
    }
  }
}
