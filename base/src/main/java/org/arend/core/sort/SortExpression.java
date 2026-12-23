package org.arend.core.sort;

import org.arend.core.context.binding.inference.InferenceVariable;
import org.arend.core.context.param.SingleDependentLink;
import org.arend.core.definition.ClassField;
import org.arend.core.expr.AppExpression;
import org.arend.core.expr.ClassCallExpression;
import org.arend.core.expr.FieldCallExpression;
import org.arend.core.expr.Expression;
import org.arend.core.expr.PiExpression;
import org.arend.core.expr.ReferenceExpression;
import org.arend.core.expr.UniverseExpression;
import org.arend.core.expr.visitor.GetTypeVisitor;
import org.arend.ext.core.level.ConstLevel;
import org.arend.ext.core.level.LevelSubstitution;
import org.arend.ext.core.ops.CMP;
import org.arend.ext.core.ops.NormalizationMode;
import org.arend.ext.core.sort.*;
import org.arend.term.concrete.Concrete;
import org.arend.typechecking.implicitargs.equations.Equations;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.*;

public sealed interface SortExpression extends CoreSortExpression permits SortExpression.Const, SortExpression.Var, SortExpression.RecursiveData, SortExpression.InfVar, SortExpression.Max, SortExpression.Pi, SortExpression.Prev, SortExpression.Succ {
  @NotNull SortExpression subst(@NotNull List<? extends Expression> arguments, @NotNull LevelSubstitution substitution, @NotNull GetTypeVisitor visitor);
  @NotNull SortExpression replaceRecursiveData(@NotNull Expression argument);
  @NotNull Sort withInfLevel();
  boolean isInfinite();

  default @NotNull SortExpression subst(@NotNull LevelSubstitution substitution) {
    return subst(Collections.emptyList(), substitution, GetTypeVisitor.INSTANCE);
  }

  default @NotNull SortExpression simplify() {
    return subst(LevelSubstitution.EMPTY);
  }

  @NotNull SortExpression withoutCat();

  @Override
  @Nullable BigInteger getSortHLevel();

  @Override
  default boolean isProp() {
    BigInteger level = getSortHLevel();
    return level != null && level.compareTo(BigInteger.ZERO) < 0;
  }

  static boolean compare(SortExpression sortExpr1, SortExpression sortExpr2, CMP cmp, Equations equations, Concrete.SourceNode sourceNode) {
    if (sortExpr1 instanceof Const(Sort sort1) && (cmp == CMP.LE && sort1.isProp() && !(sortExpr2 instanceof Const(Sort sort2) && sort2.getPLevel().hasInferenceVariables()) || cmp == CMP.GE && sort1.isOmega()) || sortExpr2 instanceof Const(Sort sort2) && (cmp == CMP.LE && sort2.isOmega() && !(sortExpr1 instanceof Const(Sort sort1) && sort1.getPLevel().hasInferenceVariables()) || cmp == CMP.GE && sort2.isProp()) || sortExpr1 instanceof Var && cmp == CMP.GE || sortExpr2 instanceof Var && cmp == CMP.LE) {
      return true;
    }

    // In the context of its definition, a sort that depends on parameters evaluates to its infinite level, as a single Var does above.
    if (cmp == CMP.LE && dependsOnlyOnParameters(sortExpr2)) {
      return compare(sortExpr1, new Const(sortExpr2.withInfLevel()), cmp, equations, sourceNode);
    }
    if (cmp == CMP.GE && dependsOnlyOnParameters(sortExpr1)) {
      return compare(new Const(sortExpr1.withInfLevel()), sortExpr2, cmp, equations, sourceNode);
    }

    switch (sortExpr1) {
      case Const(Sort sort1) when sortExpr2 instanceof Const(Sort sort2) -> {
        return Sort.compare(sort1, sort2, cmp, equations, sourceNode);
      }
      case Var var1 -> {
        if (sortExpr2 instanceof Var) {
          return var1.equals(sortExpr2);
        } else if (sortExpr2 instanceof Const(Sort sort2) && sort2.getPLevel().isClosed()) {
          return sort2.getPLevel().isInfinity() && sort2.getHLevel().isInfinity();
        }
      }
      case RecursiveData ignored -> {
        return sortExpr2 instanceof RecursiveData;
      }
      default -> {}
    }
    return equations.addEquation(sortExpr1, sortExpr2, cmp, sourceNode);
  }


  /**
   * @return true if {@code sort} contains a {@link Var} and otherwise consists only of constants, maxima, \Pi-sorts, predecessors and successors.
   */
  private static boolean dependsOnlyOnParameters(SortExpression sort) {
    return containsVar(sort) && isParametric(sort);
  }

  private static boolean containsVar(SortExpression sort) {
    return switch (sort) {
      case Var ignored -> true;
      case Max max -> max.getSorts().stream().anyMatch(SortExpression::containsVar);
      case Pi pi -> containsVar(pi.getDomain()) || containsVar(pi.getCodomain());
      case Prev prev -> containsVar(prev.getSort());
      case Succ succ -> containsVar(succ.getSort());
      default -> false;
    };
  }

  private static boolean isParametric(SortExpression sort) {
    return switch (sort) {
      case Const ignored -> true;
      case Var ignored -> true;
      case Max max -> max.getSorts().stream().allMatch(SortExpression::isParametric);
      case Pi pi -> isParametric(pi.getDomain()) && isParametric(pi.getCodomain());
      case Prev prev -> isParametric(prev.getSort());
      case Succ succ -> isParametric(succ.getSort());
      default -> false;
    };
  }

  record Const(@NotNull Sort sort) implements SortExpression, ConstSortExpression {
    @Override
    public @NotNull Sort getSort() {
      return sort;
    }

    @Override
    public @NotNull SortExpression subst(@NotNull List<? extends Expression> arguments, @NotNull LevelSubstitution substitution, @NotNull GetTypeVisitor visitor) {
      Sort newSort = sort.subst(substitution);
      return newSort == sort ? this : new Const(newSort);
    }

    @Override
    public @NotNull SortExpression replaceRecursiveData(@NotNull Expression argument) {
      return this;
    }

    @Override
    public @NotNull Sort withInfLevel() {
      return sort;
    }

    @Override
    public boolean isInfinite() {
      return sort.getPLevel().isInfinity();
    }

    @Override
    public @NotNull SortExpression simplify() {
      return this;
    }

    @Override
    public @NotNull SortExpression withoutCat() {
      return new Const(new Sort(sort.getPLevel(), new ConstLevel(sort.getHLevel().value())));
    }

    @Override
    public @Nullable BigInteger getSortHLevel() {
      ConstLevel level = sort.getHLevel();
      return level.value() == null ? null : level.value();
    }
  }

  /**
   * This SortExpression may appear only in the sort of a data type or in the result type of a function.
   *
   * @param index   refers to one of the parameters of the (data or function) definition.
   */
  record Var(int index, List<ClassField> fields, ConstLevel hLevel) implements SortExpression {
    private SortExpression getTypeUniverse(Expression expr) {
      while (expr instanceof PiExpression piExpr) {
        expr = piExpr.getCodomain();
      }
      return expr instanceof UniverseExpression universe ? universe.getSortExpression() : new Const(new Sort(Level.INFINITY, hLevel));
    }

    @Override
    public @NotNull SortExpression subst(@NotNull List<? extends Expression> arguments, @NotNull LevelSubstitution substitution, @NotNull GetTypeVisitor visitor) {
      if (index >= arguments.size()) return this;
      Expression arg = arguments.get(index);
      return arg == null ? this : visitor.getArgumentSort(arg, this);
    }

    /**
     * Computes the sort to which this variable evaluates if the corresponding argument is {@code arg}.
     */
    public @NotNull SortExpression evaluate(@NotNull Expression arg, @NotNull GetTypeVisitor visitor) {
      for (ClassField field : fields) {
        arg = arg.normalize(NormalizationMode.WHNF);
        Expression argType = visitor.getArgumentType(arg).normalize(NormalizationMode.WHNF);
        while (argType instanceof PiExpression piExpr) {
          for (SingleDependentLink param = piExpr.getParameters(); param.hasNext(); param = param.getNext()) {
            arg = AppExpression.make(arg, new ReferenceExpression(param), param.isExplicit());
          }
          argType = piExpr.getCodomain().normalize(NormalizationMode.WHNF);
        }
        if (!(argType instanceof ClassCallExpression classCall)) {
          return getTypeUniverse(field.getType());
        }

        Expression impl = classCall.getImplementation(field, arg);
        arg = impl != null ? impl : FieldCallExpression.make(field, arg);
      }

      arg = visitor.getArgumentType(arg.normalize(NormalizationMode.WHNF)).normalize(NormalizationMode.WHNF);
      while (arg instanceof PiExpression piExpr) {
        arg = piExpr.getCodomain().normalize(NormalizationMode.WHNF);
      }
      SortExpression result = arg.toSortExpression();
      if (result == null) {
        return new Const(new Sort(Level.INFINITY, hLevel));
      }
      if (!hLevel.isCat()) {
        switch (result) {
          case Const(Sort sort) -> {
            return new Const(new Sort(sort.getPLevel(), hLevel.min(sort.getHLevel())));
          }
          case Var var -> {
            return new Var(var.index, var.fields, hLevel.min(var.hLevel));
          }
          case InfVar infVar when !infVar.noCat -> {
            return new InfVar(infVar.variable, infVar.isSelfVar, true);
          }
          default -> {}
        }
      }
      return result;
    }

    @Override
    public @NotNull SortExpression replaceRecursiveData(@NotNull Expression argument) {
      return this;
    }

    @Override
    public @NotNull Sort withInfLevel() {
      return new Sort(Level.INFINITY, hLevel);
    }

    @Override
    public @NotNull SortExpression withoutCat() {
      return new Var(index, fields, new ConstLevel(hLevel.value()));
    }

    @Override
    public boolean isInfinite() {
      return true;
    }

    @Override
    public @Nullable BigInteger getSortHLevel() {
      return null;
    }
  }

  record RecursiveData() implements SortExpression {
    @Override
    public @NotNull SortExpression subst(@NotNull List<? extends Expression> arguments, @NotNull LevelSubstitution substitution, @NotNull GetTypeVisitor visitor) {
      return this;
    }

    @Override
    public @NotNull SortExpression replaceRecursiveData(@NotNull Expression argument) {
      return argument instanceof UniverseExpression universe ? universe.getSortExpression() : new Const(Sort.INFINITY);
    }

    @Override
    public @NotNull SortExpression withoutCat() {
      return this;
    }

    @Override
    public @NotNull Sort withInfLevel() {
      return Sort.INFINITY;
    }

    @Override
    public boolean isInfinite() {
      return true;
    }

    @Override
    public @Nullable BigInteger getSortHLevel() {
      return null;
    }
  }

  final class InfVar implements SortExpression {
    private final InferenceVariable variable;
    private final boolean isSelfVar;
    private final boolean noCat;
    private SortExpression sort;

    private InfVar(InferenceVariable variable, boolean isSelfVar, boolean noCat) {
      this.variable = variable;
      this.isSelfVar = isSelfVar;
      this.noCat = noCat;
    }

    public InfVar(InferenceVariable variable, boolean isSelfVar) {
      this(variable, isSelfVar, false);
    }

    public InfVar(InferenceVariable variable) {
      this(variable, false);
    }

    public InferenceVariable getVariable() {
      return variable;
    }

    private void checkIfSolved() {
      if (sort == null) {
        Expression expr = variable.getSolution();
        if (expr != null) {
          if (isSelfVar) {
            expr = expr.normalize(NormalizationMode.WHNF);
            if (expr instanceof UniverseExpression universe) {
              sort = universe.getSortExpression();
            }
          } else {
            Expression type = expr.getType();
            if (type != null) {
              type = type.normalize(NormalizationMode.WHNF);
              while (type instanceof PiExpression pi) {
                type = pi.getCodomain().normalize(NormalizationMode.WHNF);
              }
              if (type instanceof UniverseExpression universe) {
                sort = universe.getSortExpression();
              }
            }
          }
          if (sort != null) {
            if (noCat) {
              sort = sort.withoutCat();
            }
          } else {
            sort = this;
          }
        }
      }
    }

    @Override
    public @NotNull SortExpression subst(@NotNull List<? extends Expression> arguments, @NotNull LevelSubstitution substitution, @NotNull GetTypeVisitor visitor) {
      return sort == null || sort == this ? this : sort.subst(arguments, substitution, visitor);
    }

    @Override
    public @NotNull SortExpression replaceRecursiveData(@NotNull Expression argument) {
      return this;
    }

    @Override
    public @NotNull Sort withInfLevel() {
      checkIfSolved();
      return sort == null || sort == this ? new Sort(Level.INFINITY, noCat ? new ConstLevel(variable.getHLevel().value()) : variable.getHLevel()) : sort.withInfLevel();
    }

    @Override
    public @NotNull SortExpression withoutCat() {
      if (noCat) return this;
      checkIfSolved();
      return sort == null || sort == this ? new InfVar(variable, isSelfVar, true) : sort.withoutCat();
    }

    @Override
    public boolean isInfinite() {
      return false;
    }

    @Override
    public @Nullable BigInteger getSortHLevel() {
      return sort == null || sort == this ? null : sort.getSortHLevel();
    }
  }

  static @NotNull SortExpression makeMax(@NotNull List<SortExpression> sorts) {
    if (sorts.isEmpty()) return new Const(Sort.PROP);
    if (sorts.size() == 1) return sorts.getFirst();

    List<SortExpression> newSorts = new ArrayList<>(sorts.size());
    Sort result = Sort.PROP;
    for (SortExpression aSort : sorts) {
      Sort newResult = aSort instanceof Const(Sort sort) ? result.max(sort) : null;
      if (newResult != null) {
        result = newResult;
      } else if (aSort instanceof Max maxSort) {
        for (SortExpression bSort : maxSort.mySorts) {
          Sort newResult2 = bSort instanceof Const(Sort sort) ? result.max(sort) : null;
          if (newResult2 != null) {
            result = newResult2;
          } else {
            if (newSorts.isEmpty() || !newSorts.getLast().equals(bSort)) newSorts.add(bSort);
          }
        }
      } else {
        if (newSorts.isEmpty() || !newSorts.getLast().equals(aSort)) newSorts.add(aSort);
      }
    }

    if (newSorts.isEmpty()) return new Const(result);
    if (result.isProp()) return newSorts.size() == 1 ? newSorts.getFirst() : new Max(newSorts);
    newSorts.add(new Const(result));
    return new Max(newSorts);
  }

  static @NotNull SortExpression makePi(@NotNull SortExpression domain, @NotNull SortExpression codomain) {
    if (codomain.isProp()) {
      return codomain;
    }
    if (domain instanceof Const(Sort sort1)) {
      if (sort1.getPLevel().isZero()) {
        return codomain;
      }
      if (codomain instanceof Const(Sort sort2)) {
        return new Const(PiExpression.piSort(sort1, sort2));
      }
    }
    return domain.equals(codomain) ? codomain : new Pi(domain, codomain);
  }

  final class Max implements SortExpression, MaxSortExpression {
    private final List<SortExpression> mySorts;

    private Max(List<SortExpression> sorts) {
      mySorts = sorts;
    }

    @Override
    public @NotNull List<SortExpression> getSorts() {
      return mySorts;
    }

    @Override
    public @NotNull SortExpression subst(@NotNull List<? extends Expression> arguments, @NotNull LevelSubstitution substitution, @NotNull GetTypeVisitor visitor) {
      List<SortExpression> sorts = new ArrayList<>(mySorts.size());
      for (SortExpression sort : mySorts) {
        sorts.add(sort.subst(arguments, substitution, visitor));
      }
      return makeSame(sorts);
    }

    /**
     * The same as {@link #makeMax}, but returns this expression if the result coincides with it.
     */
    public @NotNull SortExpression makeSame(@NotNull List<SortExpression> sorts) {
      SortExpression result = makeMax(sorts);
      if (!(result instanceof Max max) || max.mySorts.size() != mySorts.size()) return result;
      for (int i = 0; i < mySorts.size(); i++) {
        SortExpression sort1 = max.mySorts.get(i);
        SortExpression sort2 = mySorts.get(i);
        // makeMax always creates a new constant
        if (sort1 != sort2 && !(sort1 instanceof Const(Sort aSort1) && sort2 instanceof Const(Sort aSort2) && isSame(aSort1, aSort2))) return result;
      }
      return this;
    }

    private static boolean isSame(Sort sort1, Sort sort2) {
      return !sort1.getPLevel().hasInferenceVariables() && !sort2.getPLevel().hasInferenceVariables() && sort1.equals(sort2);
    }

    @Override
    public @NotNull SortExpression replaceRecursiveData(@NotNull Expression argument) {
      List<SortExpression> sorts = new ArrayList<>(mySorts.size());
      for (SortExpression sort : mySorts) {
        sorts.add(sort.replaceRecursiveData(argument));
      }
      return makeMax(sorts);
    }

    @Override
    public @NotNull SortExpression withoutCat() {
      List<SortExpression> sorts = new ArrayList<>(mySorts.size());
      for (SortExpression sort : mySorts) {
        sorts.add(sort.withoutCat());
      }
      return makeMax(sorts);
    }

    @Override
    public @NotNull Sort withInfLevel() {
      Sort result = Sort.PROP;
      for (SortExpression sort : mySorts) {
        result = result.max(sort.withInfLevel());
      }
      return result;
    }

    @Override
    public boolean isInfinite() {
      for (SortExpression sort : mySorts) {
        if (sort.isInfinite()) return true;
      }
      return false;
    }

    @Override
    public @Nullable BigInteger getSortHLevel() {
      BigInteger result = BigInteger.ONE.negate();
      for (SortExpression sort : mySorts) {
        BigInteger level = sort.getSortHLevel();
        if (level == null) return null;
        result = result.max(level);
      }
      return result;
    }
  }

  static @NotNull SortExpression makeTrunc(@NotNull SortExpression sort, BigInteger level) {
    return makePi(sort, new Const(new Sort(new Level(BigInteger.ZERO), new ConstLevel(level))));
  }

  static @NotNull SortExpression makePrev(@NotNull SortExpression sort) {
    if (sort instanceof Const(Sort aSort)) {
      if (aSort.isProp() || aSort.isSet()) return new Const(Sort.PROP);
      ConstLevel hLevel = aSort.getHLevel();
      if (hLevel.isInfinity()) return sort;
      return new Const(new Sort(aSort.getPLevel(), new ConstLevel(hLevel.value().subtract(BigInteger.ONE))));
    }
    return new Prev(sort);
  }

  static @NotNull SortExpression makeSucc(@NotNull SortExpression sort) {
    return sort instanceof Const(Sort aSort) ? new Const(aSort.succ()) : sort instanceof Var || sort instanceof RecursiveData ? new Const(Sort.INFINITY) : new Succ(sort);
  }

  final class Pi implements SortExpression, PiSortExpression {
    private final SortExpression myDomain;
    private final SortExpression myCodomain;

    private Pi(SortExpression domain, SortExpression codomain) {
      myDomain = domain;
      myCodomain = codomain;
    }

    @Override
    public @NotNull SortExpression getDomain() {
      return myDomain;
    }

    @Override
    public @NotNull SortExpression getCodomain() {
      return myCodomain;
    }

    @Override
    public @NotNull SortExpression subst(@NotNull List<? extends Expression> arguments, @NotNull LevelSubstitution substitution, @NotNull GetTypeVisitor visitor) {
      return makeSame(myDomain.subst(arguments, substitution, visitor), myCodomain.subst(arguments, substitution, visitor));
    }

    /**
     * The same as {@link #makePi}, but returns this expression if the result coincides with it.
     */
    public @NotNull SortExpression makeSame(@NotNull SortExpression domain, @NotNull SortExpression codomain) {
      SortExpression result = makePi(domain, codomain);
      return result instanceof Pi && domain == myDomain && codomain == myCodomain ? this : result;
    }

    @Override
    public @NotNull SortExpression replaceRecursiveData(@NotNull Expression argument) {
      return makePi(myDomain.replaceRecursiveData(argument), myCodomain.replaceRecursiveData(argument));
    }

    @Override
    public @NotNull SortExpression withoutCat() {
      return new Pi(myDomain, myCodomain.withoutCat());
    }

    @Override
    public @NotNull Sort withInfLevel() {
      Sort domain = myDomain.withInfLevel();
      Sort codomain = myCodomain.withInfLevel();
      return PiExpression.piSort(domain, codomain);
    }

    @Override
    public boolean isInfinite() {
      return myDomain.isInfinite() || myCodomain.isInfinite();
    }

    @Override
    public @Nullable BigInteger getSortHLevel() {
      return myCodomain.getSortHLevel();
    }
  }

  final class Prev implements SortExpression, PreviousSortExpression {
    private final SortExpression mySort;

    public Prev(SortExpression sort) {
      mySort = sort;
    }

    @Override
    public @NotNull SortExpression getSort() {
      return mySort;
    }

    @Override
    public @NotNull SortExpression subst(@NotNull List<? extends Expression> arguments, @NotNull LevelSubstitution substitution, @NotNull GetTypeVisitor visitor) {
      return makeSame(mySort.subst(arguments, substitution, visitor));
    }

    /**
     * The same as {@link #makePrev}, but returns this expression if the result coincides with it.
     */
    public @NotNull SortExpression makeSame(@NotNull SortExpression sort) {
      SortExpression result = makePrev(sort);
      return result instanceof Prev && sort == mySort ? this : result;
    }

    @Override
    public @NotNull SortExpression replaceRecursiveData(@NotNull Expression argument) {
      return makePrev(mySort.replaceRecursiveData(argument));
    }

    @Override
    public @NotNull SortExpression withoutCat() {
      return new Prev(mySort.withoutCat());
    }

    @Override
    public @NotNull Sort withInfLevel() {
      Sort result = mySort.withInfLevel();
      return result.isSet() || result.isProp() ? Sort.PROP : result.getHLevel().isInfinity() ? result : new Sort(result.getPLevel(), new ConstLevel(result.getHLevel().value().subtract(BigInteger.ONE)));
    }

    @Override
    public boolean isInfinite() {
      return mySort.isInfinite();
    }

    @Override
    public @Nullable BigInteger getSortHLevel() {
      BigInteger level = mySort.getSortHLevel();
      return level == null ? null : level.compareTo(BigInteger.ZERO) < 0 ? level : level.subtract(BigInteger.ONE);
    }
  }

  final class Succ implements SortExpression, NextSortExpression {
    private final SortExpression mySort;

    public Succ(SortExpression sort) {
      mySort = sort;
    }

    @Override
    public @NotNull SortExpression getSort() {
      return mySort;
    }

    @Override
    public @NotNull SortExpression subst(@NotNull List<? extends Expression> arguments, @NotNull LevelSubstitution substitution, @NotNull GetTypeVisitor visitor) {
      return makeSame(mySort.subst(arguments, substitution, visitor));
    }

    /**
     * The same as {@link #makeSucc}, but returns this expression if the result coincides with it.
     */
    public @NotNull SortExpression makeSame(@NotNull SortExpression sort) {
      SortExpression result = makeSucc(sort);
      return result instanceof Succ && sort == mySort ? this : result;
    }

    @Override
    public @NotNull SortExpression replaceRecursiveData(@NotNull Expression argument) {
      return makeSucc(mySort.replaceRecursiveData(argument));
    }

    @Override
    public @NotNull SortExpression withoutCat() {
      return new Succ(mySort.withoutCat());
    }

    @Override
    public @NotNull Sort withInfLevel() {
      return mySort.withInfLevel().succ();
    }

    @Override
    public boolean isInfinite() {
      return mySort.isInfinite();
    }

    @Override
    public @Nullable BigInteger getSortHLevel() {
      BigInteger level = mySort.getSortHLevel();
      return level == null ? null : level.add(BigInteger.ONE);
    }
  }
}
