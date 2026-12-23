package org.arend.core.expr.visitor;

import org.arend.core.context.binding.EvaluatingBinding;
import org.arend.core.definition.Definition;
import org.arend.core.expr.*;
import org.arend.term.concrete.Concrete;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Collects slow comparisons of expressions together with the reasons why they are slow.
 * A comparison is slow if a lot of subexpressions are unfolded, which happens when they cannot be compared as they are.
 * The profiler is shared between threads and is disabled by default.
 */
public class ComparisonProfiler {
  private static volatile ComparisonProfiler INSTANCE = null;

  private final int myMinSteps;
  private final Queue<Entry> myEntries = new ConcurrentLinkedQueue<>();

  /**
   * Subexpressions with the given heads looked different the given number of times, and some expressions containing them were unfolded because of this.
   *
   * @param details additional information about the difference, for example, the argument in which it occurs.
   */
  public record Mismatch(String head1, String head2, String details, int count) {}

  public record Entry(@Nullable Object position, int steps, List<Mismatch> mismatches) {}

  private ComparisonProfiler(int minSteps) {
    myMinSteps = minSteps;
  }

  /**
   * @param minSteps the minimal number of unfolded pairs of expressions in reported comparisons.
   */
  public static void start(int minSteps) {
    INSTANCE = new ComparisonProfiler(minSteps);
  }

  public static void stop() {
    INSTANCE = null;
  }

  static @Nullable ComparisonProfiler getInstance() {
    return INSTANCE;
  }

  /**
   * @return the slow comparisons collected since the previous call, the slowest ones first.
   */
  public static List<Entry> takeEntries() {
    ComparisonProfiler profiler = INSTANCE;
    if (profiler == null) return Collections.emptyList();
    List<Entry> result = new ArrayList<>();
    for (Entry entry = profiler.myEntries.poll(); entry != null; entry = profiler.myEntries.poll()) {
      result.add(entry);
    }
    result.sort((e1, e2) -> Integer.compare(e2.steps, e1.steps));
    return result;
  }

  /**
   * A difference between two expressions found without unfolding them.
   *
   * @param reason   the reason why they are different if it is not clear from the expressions themselves.
   * @param argument the innermost argument in which the difference occurs.
   */
  record Difference(Expression expr1, Expression expr2, @Nullable String reason, @Nullable String argument) {
    Difference inArgument(Definition definition, String parameter) {
      return argument != null ? this : new Difference(expr1, expr2, reason, "in " + (parameter == null ? "an argument" : "'" + parameter + "'") + " of " + getDefinitionName(definition, false));
    }

    String getDetails() {
      return reason == null ? (argument == null ? "" : argument) : argument == null ? reason : reason + ", " + argument;
    }
  }

  private record MismatchKey(String head1, String head2, String details) {}

  /** The data about one comparison. */
  static class Session {
    private static final int MAX_MISMATCHES = 3;

    private final ComparisonProfiler myProfiler;
    private final Map<MismatchKey, Integer> myMismatches = new HashMap<>();
    private int mySteps = 0;

    Session(ComparisonProfiler profiler) {
      myProfiler = profiler;
    }

    /**
     * Does nothing if neither of the expressions was unfolded: comparing constructors, lambdas, etc. component by component is fast.
     */
    void addStep(Expression origExpr1, Expression normExpr1, Expression origExpr2, Expression normExpr2, @Nullable Difference difference) {
      if (!isUnfolded(origExpr1, normExpr1) && !isUnfolded(origExpr2, normExpr2)) return;
      mySteps++;
      if (difference == null) {
        difference = new Difference(origExpr1, origExpr2, null, null);
      }

      Expression expr1 = difference.expr1;
      Expression expr2 = difference.expr2;
      String head1 = describe(expr1, false);
      String head2 = describe(expr2, false);
      // Modules make names long, so they are printed only if different definitions have the same name
      if (head1.equals(head2) && getHeadDefinition(expr1) != getHeadDefinition(expr2)) {
        head1 = describe(expr1, true);
        head2 = describe(expr2, true);
      }
      myMismatches.merge(new MismatchKey(head1, head2, difference.getDetails()), 1, Integer::sum);
    }

    void finish(@Nullable Concrete.SourceNode sourceNode) {
      if (mySteps < myProfiler.myMinSteps) return;
      List<Mismatch> mismatches = new ArrayList<>();
      for (Map.Entry<MismatchKey, Integer> entry : myMismatches.entrySet()) {
        mismatches.add(new Mismatch(entry.getKey().head1, entry.getKey().head2, entry.getKey().details, entry.getValue()));
      }
      mismatches.sort(Comparator.comparingInt((Mismatch mismatch) -> -mismatch.count).thenComparing(Mismatch::head1).thenComparing(Mismatch::head2).thenComparing(Mismatch::details));
      myProfiler.myEntries.add(new Entry(sourceNode == null ? null : sourceNode.getData(), mySteps, List.copyOf(mismatches.subList(0, Math.min(MAX_MISMATCHES, mismatches.size())))));
    }
  }

  private static boolean isUnfolded(Expression expr, Expression normalized) {
    normalized = normalized.getUnderlyingExpression();
    while (expr instanceof AppExpression && normalized instanceof AppExpression) {
      expr = expr.getFunction().getUnderlyingExpression();
      normalized = normalized.getFunction().getUnderlyingExpression();
    }
    // Stuck expressions may be copied during the normalization, so we compare only heads
    return expr != normalized && !(expr.getClass() == normalized.getClass() && !(expr instanceof DefCallExpression defCall1 && normalized instanceof DefCallExpression defCall2 && defCall1.getDefinition() != defCall2.getDefinition()));
  }

  private static Definition getHeadDefinition(Expression expr) {
    expr = expr.getUnderlyingExpression();
    while (expr instanceof AppExpression) {
      expr = expr.getFunction().getUnderlyingExpression();
    }
    return expr instanceof DefCallExpression defCall ? defCall.getDefinition() : null;
  }

  /**
   * Describes the head of an expression.
   * The kinds of names are distinguished: {@code Monoid.pow} is a definition, {@code x.f (R)} is a field of a class {@code R},
   * {@code x (\let => f)} is a variable defined as {@code f}, and {@code x (local)} is any other variable.
   */
  private static String describe(Expression expr, boolean withModule) {
    String name = getName(expr, withModule);
    expr = expr.getUnderlyingExpression();
    while (expr instanceof AppExpression) {
      expr = expr.getFunction().getUnderlyingExpression();
    }
    return switch (expr) {
      case FieldCallExpression fieldCall -> name + " (" + getDefinitionName(fieldCall.getDefinition().getParentClass(), withModule) + ")";
      case ReferenceExpression ref when ref.getBinding() instanceof EvaluatingBinding binding -> name + " (\\let => " + getName(binding.getExpression(), withModule) + ")";
      case ReferenceExpression ignored -> name + " (local)";
      default -> name;
    };
  }

  private static String getDefinitionName(Definition definition, boolean withModule) {
    return (withModule ? definition.getRef().getRefFullName() : definition.getRef().getRefLongName()).toString();
  }

  private static String getName(Expression expr, boolean withModule) {
    expr = expr.getUnderlyingExpression();
    return switch (expr) {
      case AppExpression app -> getName(app.getFunction(), withModule) + " _";
      case FieldCallExpression fieldCall -> getName(fieldCall.getArgument(), withModule) + "." + fieldCall.getDefinition().getName();
      case DefCallExpression defCall -> getDefinitionName(defCall.getDefinition(), withModule);
      case ProjExpression proj -> getName(proj.getExpression(), withModule) + "." + (proj.getField() + 1);
      case TypeDestructorExpression destructor -> getName(destructor.getArgument(), withModule);
      case ReferenceExpression ref -> String.valueOf(ref.getBinding().getName());
      case InferenceReferenceExpression ignored -> "?";
      default -> "{" + expr.getClass().getSimpleName().replace("Expression", "").toLowerCase(Locale.ROOT) + "}";
    };
  }
}
