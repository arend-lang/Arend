package org.arend.module.serialization;

import com.google.protobuf.ByteString;
import org.arend.core.constructor.*;
import org.arend.core.context.binding.Binding;
import org.arend.core.context.binding.LevelVariable;
import org.arend.core.context.binding.ParamLevelVariable;
import org.arend.core.context.binding.PersistentEvaluatingBinding;
import org.arend.core.context.param.DependentLink;
import org.arend.core.context.param.SingleDependentLink;
import org.arend.core.context.param.TypedDependentLink;
import org.arend.core.definition.ClassField;
import org.arend.core.definition.Constructor;
import org.arend.core.elimtree.*;
import org.arend.core.expr.*;
import org.arend.core.expr.let.HaveClause;
import org.arend.core.expr.let.LetClause;
import org.arend.core.expr.let.LetClausePattern;
import org.arend.core.expr.visitor.ExpressionVisitor;
import org.arend.core.pattern.*;
import org.arend.core.sort.Level;
import org.arend.core.sort.Sort;
import org.arend.core.sort.SortExpression;
import org.arend.core.subst.Levels;
import org.arend.ext.core.context.BindingVariance;
import org.arend.ext.core.level.ConstLevel;
import org.arend.prelude.Prelude;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

class ExpressionSerialization implements ExpressionVisitor<Void, ExpressionProtos.Expression> {
  private final CallTargetIndexProvider myCallTargetIndexProvider;
  private final Map<Binding, Integer> myBindingsMap = new HashMap<>();
  private int myIndex;

  ExpressionSerialization(CallTargetIndexProvider callTargetIndexProvider) {
    myCallTargetIndexProvider = callTargetIndexProvider;
  }

  // Bindings

  @SuppressWarnings("UnusedReturnValue")
  private int registerBinding(Binding binding) {
    int index = myIndex++;
    myBindingsMap.put(binding, index);
    return index;
  }

  int writeBindingRef(Binding binding) {
    if (binding == null) {
      return 0;
    } else {
      Integer ref = myBindingsMap.get(binding);
      if (ref == null) {
        throw new IllegalStateException();
      }
      return ref + 1;  // zero is reserved for null
    }
  }

  // Sorts and levels

  private static ByteString writeBigInteger(BigInteger value) {
    return ByteString.copyFrom(value.toByteArray());
  }

  private LevelProtos.Level writeLevel(Level level) {
    LevelProtos.Level.Builder builder = LevelProtos.Level.newBuilder();
    if (level.isInfinity()) {
      builder.setIsInfinity(true);
      return builder.build();
    }
    builder.setConstant(writeBigInteger(level.getConstant()));
    for (Map.Entry<LevelVariable, BigInteger> entry : level.getVarPairs()) {
      if (!(entry.getKey() instanceof ParamLevelVariable var)) {
        throw new IllegalStateException("Cannot serialize level variable: " + entry.getKey());
      }
      builder.addVar(LevelProtos.Level.Var.newBuilder()
        .setIndex(var.getIndex())
        .setCoefficient(writeBigInteger(entry.getValue()))
        .build());
    }
    return builder.build();
  }

  private LevelProtos.ConstLevel writeConstLevel(ConstLevel level) {
    LevelProtos.ConstLevel.Builder builder = LevelProtos.ConstLevel.newBuilder();
    if (level.isInfinity()) {
      builder.setIsInfinity(true);
    } else {
      builder.setValue(writeBigInteger(level.value()));
    }
    builder.setIsCat(level.isCat());
    return builder.build();
  }

  LevelProtos.Sort writeSort(Sort sort) {
    LevelProtos.Sort.Builder builder = LevelProtos.Sort.newBuilder();
    builder.setPLevel(writeLevel(sort.getPLevel()));
    builder.setHLevel(writeConstLevel(sort.getHLevel()));
    return builder.build();
  }

  LevelProtos.SortExpression writeSortExpression(SortExpression sortExpr) {
    LevelProtos.SortExpression.Builder builder = LevelProtos.SortExpression.newBuilder();
    switch (sortExpr) {
      case SortExpression.Const c -> builder.setConstSort(writeSort(c.sort()));
      case SortExpression.Var v -> {
        LevelProtos.SortExpression.VarSort.Builder varBuilder = LevelProtos.SortExpression.VarSort.newBuilder();
        varBuilder.setIndex(v.index());
        for (ClassField field : v.fields()) {
          varBuilder.addField(myCallTargetIndexProvider.getDefIndex(field));
        }
        varBuilder.setHLevel(writeConstLevel(v.hLevel()));
        builder.setVarSort(varBuilder.build());
      }
      case SortExpression.RecursiveData ignored -> builder.setRecursiveData(true);
      case SortExpression.Max max -> {
        LevelProtos.SortExpression.MaxSort.Builder maxBuilder = LevelProtos.SortExpression.MaxSort.newBuilder();
        for (SortExpression sort : max.getSorts()) {
          maxBuilder.addSort(writeSortExpression(sort));
        }
        builder.setMaxSort(maxBuilder.build());
      }
      case SortExpression.Pi pi -> builder.setPiSort(LevelProtos.SortExpression.PiSort.newBuilder()
        .setDomain(writeSortExpression(pi.getDomain()))
        .setCodomain(writeSortExpression(pi.getCodomain()))
        .build());
      case SortExpression.Prev prev -> builder.setPrevSort(writeSortExpression(prev.getSort()));
      case SortExpression.Succ succ -> builder.setSuccSort(writeSortExpression(succ.getSort()));
      case SortExpression.InfVar ignored -> throw new IllegalStateException("Cannot serialize an inference sort variable");
    }
    return builder.build();
  }

  LevelProtos.Levels writeLevels(Levels levels) {
    LevelProtos.Levels.Builder builder = LevelProtos.Levels.newBuilder();
    for (Level level : levels.toList()) {
      builder.addPLevel(writeLevel(level));
    }
    return builder.build();
  }


  // Parameters

  List<ExpressionProtos.Telescope> writeParameters(DependentLink link) {
    List<ExpressionProtos.Telescope> out = new ArrayList<>();
    for (; link.hasNext(); link = link.getNext()) {
      out.add(writeSingleParameter(link));
      link = link.getNextTyped(null);
    }
    return out;
  }

  private ExpressionProtos.Telescope writeSingleParameter(DependentLink link) {
    List<String> names = new ArrayList<>();
    TypedDependentLink typed = link.getNextTyped(names);

    // If this parameter chain was already registered (e.g., Pi and Lambda share the same
    // DependentLink chain, or a SigmaExpression's parameters appear in both result type and
    // tuple body), emit an existing_ref instead of re-serializing.  We reference the first
    // link (the chain head) so that the full chain is recovered on deserialization.
    // For multi-element telescopes (UntypedDependentLink chain), we must check that ALL
    // links in the telescope are already registered.  Otherwise, re-registering some links
    // would create index mismatches: an existing_ref for a later single-element telescope
    // would resolve to the old binding, whose type references the old (not re-registered)
    // bindings, causing "Variable X is not bound" errors in the core checker.
    Integer existingIndex = myBindingsMap.get(link);
    if (existingIndex != null) {
      boolean allRegistered = true;
      if (!(link instanceof SingleDependentLink || link == typed)) {
        // Multi-variable telescope: verify all links are registered
        for (DependentLink l = link.getNext(); l != typed && l.hasNext(); l = l.getNext()) {
          if (!myBindingsMap.containsKey(l)) { allRegistered = false; break; }
        }
        if (allRegistered && !myBindingsMap.containsKey(typed)) {
          allRegistered = false;
        }
      }
      if (allRegistered) {
        ExpressionProtos.Telescope.Builder tBuilder = ExpressionProtos.Telescope.newBuilder();
        tBuilder.setExistingRef(existingIndex + 1);
        return tBuilder.build();
      }
    }

    ExpressionProtos.Telescope.Builder tBuilder = ExpressionProtos.Telescope.newBuilder();
    List<String> fixedNames = new ArrayList<>(names.size());
    for (String name : names) {
      if (name != null && name.isEmpty()) {
        throw new IllegalArgumentException();
      }
      fixedNames.add(name == null ? "" : name);
    }
    tBuilder.addAllName(fixedNames);
    tBuilder.setIsNotExplicit(!typed.isExplicit());
    tBuilder.setIsHidden(typed.isHidden());
    tBuilder.setType(writeExpr(typed.getType()));
    tBuilder.setIsProperty(typed.isProperty());
    tBuilder.setIsCovariant(typed.getVariance() == BindingVariance.COVARIANT);
    for (; link != typed; link = link.getNext()) {
      registerBinding(link);
    }
    registerBinding(typed);
    return tBuilder.build();
  }

  ExpressionProtos.SingleParameter writeParameter(DependentLink link) {
    // If this binding is already registered (e.g., pattern bindings that share identity
    // with function/case parameters), emit existing_ref to preserve object identity.
    Integer existingIndex = myBindingsMap.get(link);
    if (existingIndex != null) {
      return ExpressionProtos.SingleParameter.newBuilder()
          .setExistingRef(existingIndex + 1)
          .build();
    }
    ExpressionProtos.SingleParameter.Builder builder = ExpressionProtos.SingleParameter.newBuilder();
    if (link.getName() != null) {
      builder.setName(link.getName());
    }
    builder.setIsNotExplicit(!link.isExplicit());
    if (link instanceof TypedDependentLink) {
      builder.setType(writeExpr(link.getType()));
    }
    builder.setIsHidden(link.isHidden());
    builder.setIsCovariant(link.getVariance() == BindingVariance.COVARIANT);
    registerBinding(link);
    return builder.build();
  }

  private ExpressionProtos.TypedBinding writeBinding(Binding binding) {
    ExpressionProtos.TypedBinding.Builder builder = ExpressionProtos.TypedBinding.newBuilder();
    builder.setName(binding.getName());
    builder.setType(writeExpr(binding.getType()));
    registerBinding(binding);
    return builder.build();
  }

  // Types, Expressions and ElimTrees

  ExpressionProtos.Expression.Abs writeAbsExpr(AbsExpression expr) {
    ExpressionProtos.Expression.Abs.Builder builder = ExpressionProtos.Expression.Abs.newBuilder();
    if (expr.getBinding() != null) {
      // If the binding is already registered (e.g., class "this" shared between
      // Pi parameter and AbsExpression), emit existing_binding_ref to preserve identity.
      Integer existingRef = myBindingsMap.get(expr.getBinding());
      if (existingRef != null) {
        builder.setExistingBindingRef(existingRef + 1);
      } else {
        builder.setBinding(writeBinding(expr.getBinding()));
      }
    }
    builder.setExpression(writeExpr(expr.getExpression()));
    return builder.build();
  }

  ExpressionProtos.Expression writeExpr(Expression expr) {
    return expr.accept(this, null);
  }

  ExpressionProtos.Pattern writePattern(Pattern pattern) {
    ExpressionProtos.Pattern.Builder builder = ExpressionProtos.Pattern.newBuilder();
    if (pattern instanceof BindingPattern) {
      builder.setBinding(ExpressionProtos.Pattern.Binding.newBuilder()
        .setVar(writeParameter(((BindingPattern) pattern).getBinding())));
    } else if (pattern instanceof EmptyPattern) {
      builder.setEmpty(ExpressionProtos.Pattern.Empty.newBuilder()
        .setVar(writeParameter(pattern.getFirstBinding())));
    } else if (pattern instanceof ConstructorExpressionPattern conPattern) {
      ExpressionProtos.Pattern.ExpressionConstructor.Builder pBuilder = ExpressionProtos.Pattern.ExpressionConstructor.newBuilder();
      Binding thisBinding = conPattern.getArrayThisBinding();
      Expression dataExpr = conPattern.getDataExpression();
      if (thisBinding != null && dataExpr instanceof FunCallExpression funCall && funCall.getDefCallArguments().size() <= 2) {
        ExpressionProtos.Pattern.ExpressionConstructor.ArrayData.Builder arrayDataBuilder = ExpressionProtos.Pattern.ExpressionConstructor.ArrayData.newBuilder();
        Boolean isEmpty = conPattern.isArrayEmpty();
        if (thisBinding instanceof ClassCallExpression.ClassCallBinding) {
          arrayDataBuilder.setClassCall(writeClassCall(((ClassCallExpression.ClassCallBinding) thisBinding).getType()));
        } else {
          arrayDataBuilder.setThisBinding(registerBinding(thisBinding));
        }
        arrayDataBuilder.setKind(isEmpty == null ? ExpressionProtos.Pattern.ExpressionConstructor.ArrayData.Kind.UNKNOWN : isEmpty ? ExpressionProtos.Pattern.ExpressionConstructor.ArrayData.Kind.EMPTY : ExpressionProtos.Pattern.ExpressionConstructor.ArrayData.Kind.NON_EMPTY);
        arrayDataBuilder.setConstructor(myCallTargetIndexProvider.getDefIndex(funCall.getDefinition()));
        arrayDataBuilder.setLevels(writeLevels(funCall.getLevels()));
        if (funCall.getDefinition() == Prelude.ARRAY_CONS) {
          if (!funCall.getDefCallArguments().isEmpty() && funCall.getDefCallArguments().get(0) != null) {
            arrayDataBuilder.setLength(funCall.getDefCallArguments().getFirst().accept(this, null));
          }
          if (funCall.getDefCallArguments().size() >= 2 && funCall.getDefCallArguments().get(1) != null) {
            arrayDataBuilder.setElementsType(funCall.getDefCallArguments().get(1).accept(this, null));
          }
        } else {
          if (!funCall.getDefCallArguments().isEmpty() && funCall.getDefCallArguments().getFirst() != null) {
            arrayDataBuilder.setElementsType(funCall.getDefCallArguments().getFirst().accept(this, null));
          }
        }
        pBuilder.setArrayData(arrayDataBuilder.build());
      } else {
        pBuilder.setExpression(writeExpr(dataExpr));
      }
      for (ExpressionPattern subPattern : conPattern.getSubPatterns()) {
        pBuilder.addPattern(writePattern(subPattern));
      }
      builder.setExpressionConstructor(pBuilder.build());
    } else if (pattern instanceof ConstructorPattern) {
      ExpressionProtos.Pattern.Constructor.Builder pBuilder = ExpressionProtos.Pattern.Constructor.newBuilder();
      pBuilder.setDefinition(pattern.getDefinition() == null ? 0 : myCallTargetIndexProvider.getDefIndex(pattern.getDefinition()));
      for (Pattern subPattern : pattern.getSubPatterns()) {
        pBuilder.addPattern(writePattern(subPattern));
      }
      builder.setConstructor(pBuilder.build());
    } else {
      throw new IllegalArgumentException();
    }
    return builder.build();
  }

  private ExpressionProtos.ElimClause writeElimClause(ElimClause<Pattern> elimClause) {
    ExpressionProtos.ElimClause.Builder builder = ExpressionProtos.ElimClause.newBuilder();
    for (Pattern pattern : elimClause.getPatterns()) {
      builder.addPattern(writePattern(pattern));
    }
    if (elimClause.getExpression() != null) {
      builder.setExpression(writeExpr(elimClause.getExpression()));
    }
    return builder.build();
  }

  private ExpressionProtos.ElimTree writeElimTree(ElimTree elimTree) {
    ExpressionProtos.ElimTree.Builder builder = ExpressionProtos.ElimTree.newBuilder();
    builder.setSkip(elimTree.getSkip());
    if (elimTree instanceof LeafElimTree) {
      ExpressionProtos.ElimTree.Leaf.Builder leafBuilder = ExpressionProtos.ElimTree.Leaf.newBuilder();
      List<? extends Integer> indices = ((LeafElimTree) elimTree).getArgumentIndices();
      leafBuilder.setHasIndices(indices != null);
      if (indices != null) {
        for (Integer index : indices) {
          leafBuilder.addIndex(index);
        }
      }
      leafBuilder.setClauseIndex(((LeafElimTree) elimTree).getClauseIndex());
      builder.setLeaf(leafBuilder.build());
    } else {
      BranchElimTree branchElimTree = (BranchElimTree) elimTree;
      ExpressionProtos.ElimTree.Branch.Builder branchBuilder = ExpressionProtos.ElimTree.Branch.newBuilder();
      branchBuilder.setKeepConCall(branchElimTree.keepConCall());

      if (branchElimTree.isArray()) {
        ExpressionProtos.ElimTree.Branch.ArrayClause.Builder arrayBuilder = ExpressionProtos.ElimTree.Branch.ArrayClause.newBuilder();
        boolean withElementsType = true;
        boolean withLength = true;
        for (Map.Entry<BranchKey, ElimTree> entry : branchElimTree.getChildren()) {
          if (entry.getKey() instanceof ArrayConstructor) {
            withElementsType = ((ArrayConstructor) entry.getKey()).withElementsType();
            withLength = ((ArrayConstructor) entry.getKey()).withLength();
            if (((ArrayConstructor) entry.getKey()).getConstructor() == Prelude.EMPTY_ARRAY) {
              arrayBuilder.setEmptyElimTree(writeElimTree(entry.getValue()));
            } else {
              arrayBuilder.setConsElimTree(writeElimTree(entry.getValue()));
            }
          }
        }
        arrayBuilder.setWithElementsType(withElementsType);
        arrayBuilder.setWithLength(withLength);
        branchBuilder.setArrayClause(arrayBuilder.build());
      } else {
        // The children are hashed by identity; see DefinitionSerialization.sortKey
        List<Map.Entry<BranchKey, ElimTree>> children = new ArrayList<>(branchElimTree.getChildren());
        if (children.size() > 1) {
          children.sort(Comparator.comparing(entry -> entry.getKey() instanceof Constructor constructor ? DefinitionSerialization.sortKey(constructor.getRef()) : ""));
        }
        for (Map.Entry<BranchKey, ElimTree> entry : children) {
          if (entry.getKey() == null) {
            branchBuilder.putClauses(0, writeElimTree(entry.getValue()));
          } else if (entry.getKey() instanceof SingleConstructor) {
            ExpressionProtos.ElimTree.Branch.SingleConstructorClause.Builder singleClauseBuilder = ExpressionProtos.ElimTree.Branch.SingleConstructorClause.newBuilder();
            if (entry.getKey() instanceof TupleConstructor tuple) {
              singleClauseBuilder.setTuple(ExpressionProtos.ElimTree.Branch.SingleConstructorClause.Tuple.newBuilder()
                .setLength(tuple.getNumberOfParameters())
                .addAllPropertyIndex(tuple.getPropertyIndices())
                .build());
            } else if (entry.getKey() instanceof IdpConstructor idpConstructor) {
              singleClauseBuilder.setIdp(ExpressionProtos.ElimTree.Branch.SingleConstructorClause.Idp.newBuilder().setDirected(idpConstructor.isDirected()));
            } else if (entry.getKey() instanceof ClassConstructor classCon) {
              ExpressionProtos.ElimTree.Branch.SingleConstructorClause.Class.Builder conBuilder = ExpressionProtos.ElimTree.Branch.SingleConstructorClause.Class.newBuilder();
              conBuilder.setClassRef(myCallTargetIndexProvider.getDefIndex(classCon.getClassDefinition()));
              conBuilder.setLevels(writeLevels(classCon.getLevels()));
              for (ClassField field : DefinitionSerialization.sorted(classCon.getImplementedFields())) {
                conBuilder.addField(myCallTargetIndexProvider.getDefIndex(field));
              }
              singleClauseBuilder.setClass_(conBuilder.build());
            } else {
              throw new IllegalStateException("Unknown SingleConstructor type: " + entry.getKey().getClass());
            }
            singleClauseBuilder.setElimTree(writeElimTree(entry.getValue()));
            branchBuilder.setSingleClause(singleClauseBuilder.build());
          } else if (entry.getKey() instanceof Constructor) {
            branchBuilder.putClauses(myCallTargetIndexProvider.getDefIndex((Constructor) entry.getKey()), writeElimTree(entry.getValue()));
          } else {
            throw new IllegalStateException();
          }
        }
      }

      builder.setBranch(branchBuilder);
    }
    return builder.build();
  }

  ExpressionProtos.ElimBody writeElimBody(ElimBody elimBody) {
    ExpressionProtos.ElimBody.Builder builder = ExpressionProtos.ElimBody.newBuilder();
    for (ElimClause<Pattern> clause : elimBody.getClauses()) {
      builder.addClause(writeElimClause(clause));
    }
    builder.setElimTree(writeElimTree(elimBody.getElimTree()));
    return builder.build();
  }

  @Override
  public ExpressionProtos.Expression visitApp(AppExpression expr, Void params) {
    ExpressionProtos.Expression.App.Builder builder = ExpressionProtos.Expression.App.newBuilder();
    builder.setFunction(expr.getFunction().accept(this, null));
    builder.setArgument(expr.getArgument().accept(this, null));
    builder.setIsExplicit(expr.isExplicit());
    return ExpressionProtos.Expression.newBuilder().setApp(builder).build();
  }

  private ExpressionProtos.Expression.FunCall writeFunCall(FunCallExpression expr) {
    ExpressionProtos.Expression.FunCall.Builder builder = ExpressionProtos.Expression.FunCall.newBuilder();
    builder.setFunRef(myCallTargetIndexProvider.getDefIndex(expr.getDefinition()));
    builder.setLevels(writeLevels(expr.getLevels()));
    for (Expression arg : expr.getDefCallArguments()) {
      builder.addArgument(arg.accept(this, null));
    }
    return builder.build();
  }

  @Override
  public ExpressionProtos.Expression visitFunCall(FunCallExpression expr, Void params) {
    return ExpressionProtos.Expression.newBuilder().setFunCall(writeFunCall(expr)).build();
  }

  @Override
  public ExpressionProtos.Expression visitConCall(ConCallExpression expr, Void params) {
    ExpressionProtos.Expression.ConCalls.Builder builders = ExpressionProtos.Expression.ConCalls.newBuilder();

    while (true) {
      ExpressionProtos.Expression.ConCall.Builder builder = ExpressionProtos.Expression.ConCall.newBuilder();
      builder.setConstructorRef(myCallTargetIndexProvider.getDefIndex(expr.getDefinition()));
      builder.setRecursiveParam(expr.getDefinition().getRecursiveParameter());
      builder.setLevels(writeLevels(expr.getLevels()));
      for (Expression arg : expr.getDataTypeArguments()) {
        builder.addDatatypeArgument(arg.accept(this, null));
      }

      int recursiveParam = expr.getDefinition().getRecursiveParameter();
      List<Expression> defCallArgs = expr.getDefCallArguments();
      for (int i = 0; i < defCallArgs.size(); i++) {
        Expression arg = defCallArgs.get(i);
        if (i == recursiveParam) {
          if (!(arg instanceof ConCallExpression)) {
            recursiveParam = -1;
          } else {
            expr = (ConCallExpression) arg;
          }
        }
        if (i != recursiveParam) {
          builder.addArgument(arg.accept(this, null));
        }
      }

      builders.addConCall(builder);
      if (recursiveParam < 0 || defCallArgs.isEmpty()) {
        break;
      }
    }

    return ExpressionProtos.Expression.newBuilder().setConCalls(builders).build();
  }

  @Override
  public ExpressionProtos.Expression visitDataCall(DataCallExpression expr, Void params) {
    ExpressionProtos.Expression.DataCall.Builder builder = ExpressionProtos.Expression.DataCall.newBuilder();
    builder.setDataRef(myCallTargetIndexProvider.getDefIndex(expr.getDefinition()));
    builder.setLevels(writeLevels(expr.getLevels()));
    for (Expression arg : expr.getDefCallArguments()) {
      builder.addArgument(arg.accept(this, null));
    }
    return ExpressionProtos.Expression.newBuilder().setDataCall(builder).build();
  }

  private ExpressionProtos.Expression.ClassCall writeClassCall(ClassCallExpression expr) {
    ExpressionProtos.Expression.ClassCall.Builder builder = ExpressionProtos.Expression.ClassCall.newBuilder();
    builder.setClassRef(myCallTargetIndexProvider.getDefIndex(expr.getDefinition()));
    builder.setLevels(writeLevels(expr.getLevels()));
    // Preserve ClassCallBinding identity: if the thisBinding was already registered
    // (e.g., from a shared ClassCallExpression), emit existing_this_binding_ref and skip
    // re-serializing the entire ClassCallExpression (since it's the same Java object).
    Integer existingThisRef = myBindingsMap.get(expr.getThisBinding());
    if (existingThisRef != null) {
      builder.setExistingThisBindingRef(existingThisRef + 1);
      // Skip implementations, sort, universeKind — the deserializer will reuse the
      // original ClassCallExpression which already has all of these.
      return builder.build();
    }
    registerBinding(expr.getThisBinding());
    for (Map.Entry<ClassField, Expression> entry : expr.getImplementedHere().entrySet()) {
      builder.addFieldImpl(ExpressionProtos.Expression.ClassCall.ImplEntry.newBuilder().setField(myCallTargetIndexProvider.getDefIndex(entry.getKey())).setImpl(writeExpr(entry.getValue())));
    }
    return builder.build();
  }

  @Override
  public ExpressionProtos.Expression visitClassCall(ClassCallExpression expr, Void params) {
    return ExpressionProtos.Expression.newBuilder().setClassCall(writeClassCall(expr)).build();
  }

  @Override
  public ExpressionProtos.Expression visitReference(ReferenceExpression expr, Void params) {
    Integer ref = myBindingsMap.get(expr.getBinding());
    if (ref == null) {
      if (!(expr.getBinding() instanceof PersistentEvaluatingBinding)) {
        throw new IllegalStateException();
      }
      registerBinding(expr.getBinding());
      ExpressionProtos.Expression.EvaluatingReference.Builder builder = ExpressionProtos.Expression.EvaluatingReference.newBuilder();
      builder.setName(expr.getBinding().getName());
      builder.setExpression(((PersistentEvaluatingBinding) expr.getBinding()).getExpression().accept(this, null));
      return ExpressionProtos.Expression.newBuilder().setEvaluatingReference(builder).build();
    }

    ExpressionProtos.Expression.Reference.Builder builder = ExpressionProtos.Expression.Reference.newBuilder();
    builder.setBindingRef(ref + 1);
    return ExpressionProtos.Expression.newBuilder().setReference(builder).build();
  }

  @Override
  public ExpressionProtos.Expression visitInferenceReference(InferenceReferenceExpression expr, Void params) {
    throw new IllegalStateException();
  }

  @Override
  public ExpressionProtos.Expression visitSubst(SubstExpression expr, Void params) {
    throw new IllegalStateException();
  }

  @Override
  public ExpressionProtos.Expression visitLam(LamExpression expr, Void params) {
    ExpressionProtos.Expression.Lam.Builder builder = ExpressionProtos.Expression.Lam.newBuilder();
    builder.setParam(writeSingleParameter(expr.getParameters()));
    builder.setBody(expr.getBody().accept(this, null));
    return ExpressionProtos.Expression.newBuilder().setLam(builder).build();
  }

  ExpressionProtos.Expression.Pi visitPi(PiExpression expr) {
    ExpressionProtos.Expression.Pi.Builder builder = ExpressionProtos.Expression.Pi.newBuilder();
    builder.setParam(writeSingleParameter(expr.getParameters()));
    builder.setCodomain(expr.getCodomain().accept(this, null));
    return builder.build();
  }

  @Override
  public ExpressionProtos.Expression visitPi(PiExpression expr, Void params) {
    return ExpressionProtos.Expression.newBuilder().setPi(visitPi(expr)).build();
  }

  @Override
  public ExpressionProtos.Expression visitUniverse(UniverseExpression expr, Void params) {
    ExpressionProtos.Expression.Universe.Builder builder = ExpressionProtos.Expression.Universe.newBuilder();
    builder.setSort(writeSortExpression(expr.getSortExpression()));
    return ExpressionProtos.Expression.newBuilder().setUniverse(builder).build();
  }

  @Override
  public ExpressionProtos.Expression visitError(ErrorExpression expr, Void params) {
    ExpressionProtos.Expression.Error.Builder builder = ExpressionProtos.Expression.Error.newBuilder();
    if (expr.getExpression() != null && expr.isGoal()) {
      builder.setExpression(expr.getExpression().accept(this, null));
    }
    builder.setIsGoal(expr.isGoal());
    if (expr.getGoalName() != null) {
      builder.setGoalName(expr.getGoalName());
    }
    return ExpressionProtos.Expression.newBuilder().setError(builder).build();
  }

  @Override
  public ExpressionProtos.Expression visitTuple(TupleExpression expr, Void params) {
    ExpressionProtos.Expression.Tuple.Builder builder = ExpressionProtos.Expression.Tuple.newBuilder();
    for (Expression field : expr.getFields()) {
      builder.addField(field.accept(this, null));
    }
    builder.setType(writeSigma(expr.getSigmaType()));
    return ExpressionProtos.Expression.newBuilder().setTuple(builder).build();
  }

  private ExpressionProtos.Expression.Sigma writeSigma(SigmaExpression sigma) {
    ExpressionProtos.Expression.Sigma.Builder builder = ExpressionProtos.Expression.Sigma.newBuilder();
    builder.addAllParam(writeParameters(sigma.getParameters()));
    return builder.build();
  }

  @Override
  public ExpressionProtos.Expression visitSigma(SigmaExpression expr, Void params) {
    return ExpressionProtos.Expression.newBuilder().setSigma(writeSigma(expr)).build();
  }

  @Override
  public ExpressionProtos.Expression visitProj(ProjExpression expr, Void params) {
    ExpressionProtos.Expression.Proj.Builder builder = ExpressionProtos.Expression.Proj.newBuilder();
    builder.setExpression(expr.getExpression().accept(this, null));
    builder.setField(expr.getField());
    builder.setBoxed(expr.isBoxed());
    return ExpressionProtos.Expression.newBuilder().setProj(builder).build();
  }

  @Override
  public ExpressionProtos.Expression visitNew(NewExpression expr, Void params) {
    ExpressionProtos.Expression.New.Builder builder = ExpressionProtos.Expression.New.newBuilder();
    if (expr.getRenewExpression() != null) {
      builder.setRenew(writeExpr(expr.getRenewExpression()));
    }
    builder.setClassCall(writeClassCall(expr.getClassCall()));
    return ExpressionProtos.Expression.newBuilder().setNew(builder).build();
  }

  @Override
  public ExpressionProtos.Expression visitPEval(PEvalExpression expr, Void params) {
    ExpressionProtos.Expression.PEval.Builder builder = ExpressionProtos.Expression.PEval.newBuilder();
    builder.setExpression(expr.getExpression().accept(this, null));
    return ExpressionProtos.Expression.newBuilder().setPEval(builder).build();
  }

  @Override
  public ExpressionProtos.Expression visitBox(BoxExpression expr, Void params) {
    return ExpressionProtos.Expression.newBuilder().setBox(ExpressionProtos.Expression.Box.newBuilder()
      .setExpression(expr.getExpression().accept(this, null))
      .setType(expr.getType().accept(this, null))
    ).build();
  }

  @Override
  public ExpressionProtos.Expression visitLet(LetExpression letExpression, Void params) {
    ExpressionProtos.Expression.Let.Builder builder = ExpressionProtos.Expression.Let.newBuilder();
    builder.setIsStrict(letExpression.isStrict());
    for (HaveClause letClause : letExpression.getClauses()) {
      Integer existingIndex = myBindingsMap.get(letClause);
      if (existingIndex != null) {
        // This clause was already registered (shared LetExpression in a DAG).
        // Emit existing_ref to preserve binding identity on deserialization.
        builder.addClause(ExpressionProtos.Expression.Let.Clause.newBuilder()
            .setExistingRef(existingIndex + 1));
        continue;
      }
      ExpressionProtos.Expression.Let.Clause.Builder letBuilder = ExpressionProtos.Expression.Let.Clause.newBuilder()
        .setIsLet(letClause instanceof LetClause)
        .setIsCovariant(letClause.getVariance() != BindingVariance.INVARIANT)
        .setPattern(writeLetClausePattern(letClause.getPattern()))
        .setExpression(writeExpr(letClause.getExpression()));
      if (letClause.getName() != null) {
        letBuilder.setName(letClause.getName());
      }
      builder.addClause(letBuilder);
      registerBinding(letClause);
    }
    builder.setExpression(letExpression.getExpression().accept(this, null));
    return ExpressionProtos.Expression.newBuilder().setLet(builder).build();
  }

  private ExpressionProtos.Expression.Let.Pattern writeLetClausePattern(LetClausePattern pattern) {
    ExpressionProtos.Expression.Let.Pattern.Builder builder = ExpressionProtos.Expression.Let.Pattern.newBuilder();
    if (pattern.isMatching()) {
      List<? extends ClassField> fields = pattern.getFields();
      if (fields != null) {
        builder.setKind(ExpressionProtos.Expression.Let.Pattern.Kind.RECORD);
        for (ClassField field : fields) {
          builder.addField(myCallTargetIndexProvider.getDefIndex(field));
        }
      } else {
        builder.setKind(ExpressionProtos.Expression.Let.Pattern.Kind.TUPLE);
      }
      for (LetClausePattern subPattern : pattern.getPatterns()) {
        builder.addPattern(writeLetClausePattern(subPattern));
      }
    } else {
      builder.setKind(ExpressionProtos.Expression.Let.Pattern.Kind.NAME);
      if (pattern.getName() != null) {
        builder.setName(pattern.getName());
      }
    }
    return builder.build();
  }

  @Override
  public ExpressionProtos.Expression visitCase(CaseExpression expr, Void params) {
    ExpressionProtos.Expression.Case.Builder builder = ExpressionProtos.Expression.Case.newBuilder();
    builder.setIsSFunc(expr.isSCase());
    builder.setElimBody(writeElimBody(expr.getElimBody()));
    builder.addAllParam(writeParameters(expr.getParameters()));
    builder.setResultType(writeExpr(expr.getResultType()));
    if (expr.getResultTypeLevel() != null) {
      builder.setResultTypeLevel(writeExpr(expr.getResultTypeLevel()));
    }
    for (Expression argument : expr.getArguments()) {
      builder.addArgument(writeExpr(argument));
    }
    return ExpressionProtos.Expression.newBuilder().setCase(builder).build();
  }

  @Override
  public ExpressionProtos.Expression visitOfType(OfTypeExpression expr, Void params) {
    throw new IllegalStateException();
  }

  @Override
  public ExpressionProtos.Expression visitInteger(IntegerExpression expr, Void params) {
    if (expr instanceof SmallIntegerExpression) {
      ExpressionProtos.Expression.SmallInteger.Builder builder = ExpressionProtos.Expression.SmallInteger.newBuilder();
      builder.setValue(((SmallIntegerExpression) expr).getInteger());
      return ExpressionProtos.Expression.newBuilder().setSmallInteger(builder).build();
    } else {
      ExpressionProtos.Expression.BigInteger.Builder builder = ExpressionProtos.Expression.BigInteger.newBuilder();
      builder.setValue(ByteString.copyFrom(expr.getBigInteger().toByteArray()));
      return ExpressionProtos.Expression.newBuilder().setBigInteger(builder).build();
    }
  }

  @Override
  public ExpressionProtos.Expression visitTypeConstructor(TypeConstructorExpression expr, Void params) {
    ExpressionProtos.Expression.TypeConstructor.Builder builder = ExpressionProtos.Expression.TypeConstructor.newBuilder();
    builder.setFunRef(myCallTargetIndexProvider.getDefIndex(expr.getDefinition()));
    builder.setLevels(writeLevels(expr.getLevels()));
    builder.setClauseIndex(expr.getClauseIndex());
    for (Expression arg : expr.getClauseArguments()) {
      builder.addClauseArgument(arg.accept(this, null));
    }
    builder.setArgument(expr.getArgument().accept(this, null));
    return ExpressionProtos.Expression.newBuilder().setTypeConstructor(builder.build()).build();
  }

  @Override
  public ExpressionProtos.Expression visitTypeDestructor(TypeDestructorExpression expr, Void params) {
    ExpressionProtos.Expression.TypeDestructor.Builder builder = ExpressionProtos.Expression.TypeDestructor.newBuilder();
    builder.setFunRef(myCallTargetIndexProvider.getDefIndex(expr.getDefinition()));
    builder.setArgument(expr.getArgument().accept(this, null));
    return ExpressionProtos.Expression.newBuilder().setTypeDestructor(builder.build()).build();
  }

  @Override
  public ExpressionProtos.Expression visitArray(ArrayExpression expr, Void params) {
    ExpressionProtos.Expression.Array.Builder builder = ExpressionProtos.Expression.Array.newBuilder();
    builder.setElementsType(writeExpr(expr.getElementsType()));
    for (Expression element : expr.getElements()) {
      builder.addElement(writeExpr(element));
    }
    if (expr.getTail() != null) {
      builder.setTail(writeExpr(expr.getTail()));
    }
    return ExpressionProtos.Expression.newBuilder().setArray(builder.build()).build();
  }

  @Override
  public ExpressionProtos.Expression visitPath(PathExpression expr, Void params) {
    ExpressionProtos.Expression.Path.Builder builder = ExpressionProtos.Expression.Path.newBuilder();
    builder.setArgumentType(writeExpr(expr.getArgumentType()));
    builder.setArgument(writeExpr(expr.getArgument()));
    builder.setDirected(expr.isDirected());
    return ExpressionProtos.Expression.newBuilder().setPath(builder.build()).build();
  }

  @Override
  public ExpressionProtos.Expression visitAt(AtExpression expr, Void params) {
    ExpressionProtos.Expression.At.Builder builder = ExpressionProtos.Expression.At.newBuilder();
    builder.setPathArgument(writeExpr(expr.getPathArgument()));
    builder.setIntervalArgument(writeExpr(expr.getIntervalArgument()));
    builder.setDirected(expr.isDirected());
    return ExpressionProtos.Expression.newBuilder().setAt(builder.build()).build();
  }

  @Override
  public ExpressionProtos.Expression visitPathType(PathTypeExpression expr, Void params) {
    ExpressionProtos.Expression.PathType.Builder builder = ExpressionProtos.Expression.PathType.newBuilder();
    builder.setArgumentType(writeExpr(expr.getArgumentType()));
    builder.setLeftArgument(writeExpr(expr.getLeftArgument()));
    builder.setRightArgument(writeExpr(expr.getRightArgument()));
    builder.setDirected(expr.isDirected());
    return ExpressionProtos.Expression.newBuilder().setPathType(builder.build()).build();
  }

  @Override
  public ExpressionProtos.Expression visitFieldCall(FieldCallExpression expr, Void params) {
    ExpressionProtos.Expression.FieldCall.Builder builder = ExpressionProtos.Expression.FieldCall.newBuilder();
    builder.setFieldRef(myCallTargetIndexProvider.getDefIndex(expr.getDefinition()));
    builder.setExpression(expr.getArgument().accept(this, null));
    return ExpressionProtos.Expression.newBuilder().setFieldCall(builder).build();
  }
}
