package org.arend.module.serialization;

import com.google.protobuf.ByteString;
import org.arend.core.context.binding.LevelVariable;
import org.arend.core.context.binding.ParamLevelVariable;
import org.arend.core.context.param.DependentLink;
import org.arend.core.definition.*;
import org.arend.core.elimtree.Body;
import org.arend.core.elimtree.ElimBody;
import org.arend.core.elimtree.IntervalElim;
import org.arend.core.expr.AbsExpression;
import org.arend.core.expr.Expression;
import org.arend.core.pattern.BindingPattern;
import org.arend.core.pattern.ConstructorExpressionPattern;
import org.arend.core.pattern.EmptyPattern;
import org.arend.core.pattern.ExpressionPattern;
import org.arend.core.subst.Levels;
import org.arend.ext.core.definition.CoreDefinition;
import org.arend.ext.reference.Precedence;
import org.arend.ext.serialization.ArendSerializer;
import org.arend.ext.userData.Key;
import org.arend.ext.serialization.SerializableKey;
import org.arend.ext.module.ModuleLocation;
import org.arend.naming.reference.GlobalReferable;
import org.arend.naming.reference.LocatedReferable;
import org.arend.naming.reference.MetaReferable;
import org.arend.naming.reference.TCDefReferable;
import org.arend.typechecking.order.dependency.DependencyListener;
import org.arend.ext.util.Pair;
import org.jetbrains.annotations.NotNull;

import java.util.*;

public class DefinitionSerialization implements ArendSerializer {
  private final CallTargetIndexProvider myCallTargetIndexProvider;
  private final DependencyListener myDependencyListener;

  public DefinitionSerialization(CallTargetIndexProvider callTargetIndexProvider, DependencyListener dependencyListener) {
    myCallTargetIndexProvider = callTargetIndexProvider;
    myDependencyListener = dependencyListener;
  }

  // Many sets and maps of definitions in the core are unordered, and are often hashed by identity or (Set.copyOf)
  // iterated in a randomized order.  Writing them in a fixed order makes serialization deterministic: the same
  // module gives the same bytes on every run and after a round trip through the binary format.  The order also
  // matters beyond the collection itself since call target indices are assigned on first use.

  static String sortKey(LocatedReferable referable) {
    ModuleLocation location = referable.getLocation();
    return (location == null ? "" : location.getLibraryName() + ":" + location.getModulePath()) + ":" + referable.getRefLongName();
  }

  private static <T extends LocatedReferable> List<T> sortedRefs(Collection<? extends T> referables) {
    List<T> result = new ArrayList<>(referables);
    if (result.size() > 1) result.sort(Comparator.comparing(DefinitionSerialization::sortKey));
    return result;
  }

  static <T extends Definition> List<T> sorted(Collection<? extends T> definitions) {
    List<T> result = new ArrayList<>(definitions);
    if (result.size() > 1) result.sort(Comparator.comparing(definition -> sortKey(definition.getRef())));
    return result;
  }

  private static <K extends Definition, V> List<Map.Entry<K, V>> sortedEntries(Collection<? extends Map.Entry<K, V>> entries) {
    List<Map.Entry<K, V>> result = new ArrayList<>(entries);
    if (result.size() > 1) result.sort(Comparator.comparing(entry -> sortKey(entry.getKey().getRef())));
    return result;
  }

  DefinitionProtos.Definition writeDefinition(Definition definition) {
    final ExpressionSerialization defSerializer = new ExpressionSerialization(myCallTargetIndexProvider);

    final DefinitionProtos.Definition.Builder out = DefinitionProtos.Definition.newBuilder();
    out.putAllUserData(writeUserData(definition));
    out.setNoErrors(definition.status().noErrors());
    out.setHasErrors(definition.status().hasErrors());
    out.setHasGoals(definition.getGoals().contains(definition));
    out.addAllLevelParam(writeLevelParameters(definition.getLevelParameters()));
    for (Pair<TCDefReferable, Integer> pair : definition.getParametersOriginalDefinitions()) {
      out.addParameterOriginalDef(writeParameterOriginalDef(pair));
    }
    Set<TCDefReferable> usedInstances = definition.getUsedInstances();
    if (usedInstances != null) {
      out.setInstancesKnown(true);
      for (TCDefReferable instance : sortedRefs(usedInstances)) {
        out.addUsedInstance(myCallTargetIndexProvider.getDefIndex(instance));
      }
    }

    if (definition instanceof TopLevelDefinition topDef) {
      for (TCDefReferable attribute : topDef.getAttributes()) {
        out.addAttribute(myCallTargetIndexProvider.getDefIndex(attribute));
      }
    }

    for (FunctionDefinition axiom : sorted(definition.getAxioms())) {
      out.addAxiom(myCallTargetIndexProvider.getDefIndex(axiom));
    }

    for (TCDefReferable dependency : sortedRefs(myDependencyListener.getDependencies(definition.getRef()))) {
      if (dependency instanceof MetaReferable) {
        out.addMetaRef(myCallTargetIndexProvider.getDefIndex(dependency));
      }
    }

    if (definition instanceof ClassDefinition) {
      // type cannot possibly have errors
      out.setClass_(writeClassDefinition(defSerializer, (ClassDefinition) definition));
    } else if (definition instanceof DataDefinition) {
      out.setData(writeDataDefinition(defSerializer, (DataDefinition) definition));
    } else if (definition instanceof DConstructor) {
      out.setConstructor(writeDConstructor(defSerializer, (DConstructor) definition));
    } else if (definition instanceof FunctionDefinition) {
      out.setFunction(writeFunctionDefinition(defSerializer, (FunctionDefinition) definition));
    } else if (definition instanceof MetaTopDefinition) {
      out.setMeta(writeMetaDefinition(defSerializer, (MetaTopDefinition) definition));
    } else {
      throw new IllegalStateException();
    }

    return out.build();
  }

  private Map<String, ByteString> writeUserData(Definition definition) {
    Map<String, ByteString> result = new TreeMap<>();
    List<Map.Entry<Key<?>, Object>> entries = new ArrayList<>();
    for (Map.Entry<Key<?>, Object> entry : definition.getUserDataMap().entrySet()) {
      if (entry.getKey() instanceof SerializableKey) entries.add(entry);
    }
    // Serializing a value can assign call target indices, so the order matters
    entries.sort(Comparator.comparing(entry -> ((SerializableKey<?>) entry.getKey()).getName()));
    for (Map.Entry<Key<?>, Object> entry : entries) {
      //noinspection unchecked
      SerializableKey<Object> key = (SerializableKey<Object>) entry.getKey();
      result.put(key.getName(), ByteString.copyFrom(key.serialize(this, entry.getValue())));
    }
    return result;
  }

  private DefinitionProtos.Definition.LevelParameter writeLevelParameter(LevelVariable parameter) {
    DefinitionProtos.Definition.LevelParameter.Builder builder = DefinitionProtos.Definition.LevelParameter.newBuilder();
    if (parameter instanceof ParamLevelVariable) {
      builder.setName(parameter.getName());
      builder.setIndex(((ParamLevelVariable) parameter).getIndex());
    }
    return builder.build();
  }

  private List<DefinitionProtos.Definition.LevelParameter> writeLevelParameters(List<? extends LevelVariable> parameters) {
    List<DefinitionProtos.Definition.LevelParameter> result = new ArrayList<>(parameters.size());
    for (LevelVariable parameter : parameters) {
      result.add(writeLevelParameter(parameter));
    }
    return result;
  }

  private DefinitionProtos.Definition.ClassData writeClassDefinition(ExpressionSerialization defSerializer, ClassDefinition definition) {
    DefinitionProtos.Definition.ClassData.Builder builder = DefinitionProtos.Definition.ClassData.newBuilder();

    for (Map.Entry<ClassDefinition, Levels> entry : sortedEntries(definition.getSuperLevels().entrySet())) {
      builder.putSuperLevels(myCallTargetIndexProvider.getDefIndex(entry.getKey()), defSerializer.writeLevels(entry.getValue()));
    }

    for (ClassField field : definition.getPersonalFields()) {
      DefinitionProtos.Definition.ClassData.Field.Builder fBuilder = DefinitionProtos.Definition.ClassData.Field.newBuilder();
      fBuilder.setReferable(writeReferable(field));
      fBuilder.setType(defSerializer.visitPi(field.getType()));
      if (field.getTypeLevel() != null) {
        fBuilder.setTypeLevel(defSerializer.writeExpr(field.getTypeLevel()));
      }
      // fBuilder.setResultTypeLevel(field.getResultTypeLevel());
      fBuilder.setNumberOfParameters(field.getNumberOfParameters());
      fBuilder.setIsExplicit(field.getReferable().isExplicitField());
      fBuilder.setIsParameter(field.getReferable().isParameterField());
      fBuilder.setIsRealParameter(field.getReferable().isRealParameterField());
      fBuilder.setIsProperty(field.isProperty());
      fBuilder.setIsHideable(field.isHideable());
      fBuilder.putAllUserData(writeUserData(field));
      builder.addPersonalField(fBuilder.build());
    }

    for (ClassField classField : definition.getNotImplementedFields()) {
      builder.addFieldRef(myCallTargetIndexProvider.getDefIndex(classField));
    }
    for (Map.Entry<ClassField, AbsExpression> impl : sortedEntries(definition.getImplemented())) {
      builder.putImplementations(myCallTargetIndexProvider.getDefIndex(impl.getKey()), defSerializer.writeAbsExpr(impl.getValue()));
    }
    for (Map.Entry<ClassField, Pair<AbsExpression,Boolean>> defaultImpl : sortedEntries(definition.getDefaults())) {
      builder.putDefaults(myCallTargetIndexProvider.getDefIndex(defaultImpl.getKey()), DefinitionProtos.Definition.DefaultData.newBuilder()
          .setExpr(defSerializer.writeAbsExpr(defaultImpl.getValue().proj1))
          .setIsFunc(defaultImpl.getValue().proj2).build());
    }
    for (Map.Entry<ClassField, Set<ClassField>> entry : sortedEntries(definition.getDefaultDependencies().entrySet())) {
      builder.putDefaultDependencies(myCallTargetIndexProvider.getDefIndex(entry.getKey()), writeRefList(entry.getValue()));
    }
    for (Map.Entry<ClassField, Set<ClassField>> entry : sortedEntries(definition.getDefaultImplDependencies().entrySet())) {
      builder.putDefaultImplDependencies(myCallTargetIndexProvider.getDefIndex(entry.getKey()), writeRefList(entry.getValue()));
    }
    for (var entry : sortedEntries(definition.getOverriddenFields())) {
      builder.putOverriddenField(myCallTargetIndexProvider.getDefIndex(entry.getKey()), DefinitionProtos.Definition.OverriddenData.newBuilder()
        .setType(defSerializer.visitPi(entry.getValue().proj1))
        .setOriginalClass(myCallTargetIndexProvider.getDefIndex(entry.getValue().proj2))
        .build());
    }
    for (ClassField field : sorted(definition.getCovariantFields())) {
      builder.addCovariantField(myCallTargetIndexProvider.getDefIndex(field));
    }
    builder.setSort(defSerializer.writeSortExpression(definition.getSortExpression()));

    for (ClassDefinition classDefinition : definition.getSuperClasses()) {
      builder.addSuperClassRef(myCallTargetIndexProvider.getDefIndex(classDefinition));
    }

    if (definition.getClassifyingField() != null) {
      builder.setCoercingFieldRef(myCallTargetIndexProvider.getDefIndex(definition.getClassifyingField()));
    } else {
      builder.setCoercingFieldRef(-1);
    }
    builder.setIsRecord(definition.isRecord());

    if (!definition.getCoerceData().isEmpty()) {
      builder.setCoerceData(writeCoerceData(definition.getCoerceData()));
    }

    for (ClassDefinition.ParametersLevel parametersLevel : definition.getParametersLevels()) {
      DefinitionProtos.Definition.ClassParametersLevel.Builder parametersLevelBuilder = DefinitionProtos.Definition.ClassParametersLevel.newBuilder();
      parametersLevelBuilder.setParametersLevel(writeParametersLevel(defSerializer, parametersLevel));
      if (parametersLevel.fields != null) {
        for (ClassField field : parametersLevel.fields) {
          parametersLevelBuilder.addField(myCallTargetIndexProvider.getDefIndex(field));
        }
      }
      if (parametersLevel.strictList != null) {
        parametersLevelBuilder.setIsStrict(true);
        for (Pair<ClassDefinition, Set<ClassField>> pair : parametersLevel.strictList) {
          DefinitionProtos.Definition.ClassParametersLevel.ClassExtSig.Builder sig = DefinitionProtos.Definition.ClassParametersLevel.ClassExtSig.newBuilder();
          if (pair != null) {
            sig.setClassDef(myCallTargetIndexProvider.getDefIndex(pair.proj1));
            for (ClassField field : sorted(pair.proj2)) {
              sig.addField(myCallTargetIndexProvider.getDefIndex(field));
            }
          }
          parametersLevelBuilder.addClassExtSig(sig.build());
        }
      }
      builder.addParametersLevel(parametersLevelBuilder.build());
    }

    for (ClassField goodThisField : sorted(definition.getGoodThisFields())) {
      builder.addGoodField(myCallTargetIndexProvider.getDefIndex(goodThisField));
    }

    for (ClassField typeClassField : sorted(definition.getTypeClassFields())) {
      builder.addTypeClassField(myCallTargetIndexProvider.getDefIndex(typeClassField));
    }

    return builder.build();
  }

  private DefinitionProtos.Definition.RefList writeRefList(Collection<? extends Definition> definitions) {
    DefinitionProtos.Definition.RefList.Builder builder = DefinitionProtos.Definition.RefList.newBuilder();
    for (Definition definition : sorted(definitions)) {
      builder.addRef(getDefIndex(definition));
    }
    return builder.build();
  }

  private DefinitionProtos.Definition.TypeClassParameterKind writeTypeClassParameterKind(Definition.TypeClassParameterKind kind) {
    return switch (kind) {
      case YES -> DefinitionProtos.Definition.TypeClassParameterKind.YES;
      case NO -> DefinitionProtos.Definition.TypeClassParameterKind.NO;
      case ONLY_LOCAL -> DefinitionProtos.Definition.TypeClassParameterKind.ONLY_LOCAL;
    };
  }

  private DefinitionProtos.Definition.DataData writeDataDefinition(ExpressionSerialization defSerializer, DataDefinition definition) {
    DefinitionProtos.Definition.DataData.Builder builder = DefinitionProtos.Definition.DataData.newBuilder();

    builder.setHasEnclosingClass(definition.getEnclosingClass() != null);
    builder.addAllParam(defSerializer.writeParameters(definition.getParameters()));
    if (definition.getParametersTypecheckingOrder() != null) {
      builder.addAllParametersTypecheckingOrder(definition.getParametersTypecheckingOrder());
    }
    builder.addAllGoodThisParameters(definition.getGoodThisParameters());
    for (Definition.TypeClassParameterKind kind : definition.getTypeClassParameters()) {
      builder.addTypeClassParameters(writeTypeClassParameterKind(kind));
    }
    builder.addAllParametersLevels(writeParametersLevels(defSerializer, definition.getParametersLevels()));
    for (Definition recursiveDefinition : sorted(definition.getRecursiveDefinitions())) {
      builder.addRecursiveDefinition(myCallTargetIndexProvider.getDefIndex(recursiveDefinition));
    }

    for (Constructor constructor : definition.getConstructors()) {
      DefinitionProtos.Definition.DataData.Constructor.Builder cBuilder = DefinitionProtos.Definition.DataData.Constructor.newBuilder();
      cBuilder.setReferable(writeReferable(constructor));
      if (constructor.getPatterns() != null) {
        for (ExpressionPattern pattern : constructor.getPatterns()) {
          cBuilder.addPattern(defSerializer.writePattern(pattern));
        }
      }
      cBuilder.addAllParam(defSerializer.writeParameters(constructor.getParameters()));
      if (constructor.getParametersTypecheckingOrder() != null) {
        cBuilder.addAllParametersTypecheckingOrder(constructor.getParametersTypecheckingOrder());
      }
      cBuilder.addAllStrictParameters(constructor.getStrictParameters());
      cBuilder.addAllGoodThisParameters(constructor.getGoodThisParameters());
      for (Definition.TypeClassParameterKind kind : constructor.getTypeClassParameters()) {
        cBuilder.addTypeClassParameters(writeTypeClassParameterKind(kind));
      }
      if (constructor.getBody() != null) {
        cBuilder.setConditions(writeBody(defSerializer, constructor.getBody()));
      }
      cBuilder.putAllUserData(writeUserData(constructor));
      cBuilder.setRecursiveParameter(constructor.getRecursiveParameter() + 1);

      builder.addConstructor(cBuilder.build());
    }

    builder.setSort(defSerializer.writeSortExpression(definition.getSortExpression()));
    if (definition.getTruncatedLevel() != null) {
      builder.setTruncatedLevel(ByteString.copyFrom(definition.getTruncatedLevel().toByteArray()));
    }
    builder.setIsSquashed(definition.isSquashed());
    if (definition.getSquasher() != null) {
      builder.setSquasher(myCallTargetIndexProvider.getDefIndex(definition.getSquasher()));
    }
    int i = 0;
    for (DependentLink link = definition.getParameters(); link.hasNext(); link = link.getNext()) {
      builder.addCovariantParameter(definition.isCovariant(i++));
    }

    if (!definition.getCoerceData().isEmpty()) {
      builder.setCoerceData(writeCoerceData(definition.getCoerceData()));
    }

    return builder.build();
  }

  private DefinitionProtos.Definition.CoerceData writeCoerceData(CoerceData coerceData) {
    DefinitionProtos.Definition.CoerceData.Builder builder = DefinitionProtos.Definition.CoerceData.newBuilder();
    for (Map.Entry<CoerceData.Key, List<Definition>> entry : sortedCoerceEntries(coerceData.getMapFrom())) {
      builder.addCoerceFrom(writeCoerceDataElement(entry));
    }
    for (Map.Entry<CoerceData.Key, List<Definition>> entry : sortedCoerceEntries(coerceData.getMapTo())) {
      builder.addCoerceTo(writeCoerceDataElement(entry));
    }
    return builder.build();
  }

  private static List<Map.Entry<CoerceData.Key, List<Definition>>> sortedCoerceEntries(Collection<Map.Entry<CoerceData.Key, List<Definition>>> entries) {
    List<Map.Entry<CoerceData.Key, List<Definition>>> result = new ArrayList<>(entries);
    if (result.size() > 1) {
      // Constant keys first, in a fixed order, then definition keys by name
      result.sort(Comparator.comparing(entry -> entry.getKey() instanceof CoerceData.DefinitionKey key
        ? "1" + sortKey(key.definition().getRef())
        : "0" + entry.getKey().getClass().getSimpleName()));
    }
    return result;
  }

  private DefinitionProtos.Definition.CoerceData.Element writeCoerceDataElement(Map.Entry<CoerceData.Key, List<Definition>> entry) {
    DefinitionProtos.Definition.CoerceData.Element.Builder elementBuilder = DefinitionProtos.Definition.CoerceData.Element.newBuilder();
    if (entry.getKey() instanceof CoerceData.DefinitionKey) {
      elementBuilder.setDefinitionKey(DefinitionProtos.Definition.CoerceData.DefinitionKey.newBuilder().setClassifyingDef(myCallTargetIndexProvider.getDefIndex(((CoerceData.DefinitionKey) entry.getKey()).definition())));
    } else if (entry.getKey() instanceof CoerceData.PiKey) {
      elementBuilder.setConstantKey(DefinitionProtos.Definition.CoerceData.ConstantKey.PI);
    } else if (entry.getKey() instanceof CoerceData.SigmaKey) {
      elementBuilder.setConstantKey(DefinitionProtos.Definition.CoerceData.ConstantKey.SIGMA);
    } else if (entry.getKey() instanceof CoerceData.UniverseKey) {
      elementBuilder.setConstantKey(DefinitionProtos.Definition.CoerceData.ConstantKey.UNIVERSE);
    } else if (entry.getKey() instanceof CoerceData.AnyKey) {
      elementBuilder.setConstantKey(DefinitionProtos.Definition.CoerceData.ConstantKey.ANY);
    } else {
      throw new IllegalStateException();
    }
    for (Definition def : entry.getValue()) {
      elementBuilder.addCoercingDef(myCallTargetIndexProvider.getDefIndex(def));
    }
    return elementBuilder.build();
  }

  private DefinitionProtos.Definition.ParametersLevel writeParametersLevel(ExpressionSerialization defSerializer, ParametersLevel parametersLevel) {
    DefinitionProtos.Definition.ParametersLevel.Builder builder = DefinitionProtos.Definition.ParametersLevel.newBuilder();
    builder.setHasParameters(parametersLevel.parameters != null);
    if (parametersLevel.parameters != null) {
      builder.addAllParameter(defSerializer.writeParameters(parametersLevel.parameters));
    }
    if (parametersLevel.level != null) {
      builder.setLevel(ByteString.copyFrom(parametersLevel.level.toByteArray()));
    }
    return builder.build();
  }

  private List<DefinitionProtos.Definition.ParametersLevel> writeParametersLevels(ExpressionSerialization defSerializer, List<? extends ParametersLevel> parametersLevels) {
    List<DefinitionProtos.Definition.ParametersLevel> result = new ArrayList<>();
    for (ParametersLevel parametersLevel : parametersLevels) {
      result.add(writeParametersLevel(defSerializer, parametersLevel));
    }
    return result;
  }

  private DefinitionProtos.Definition.ParameterOriginalDef writeParameterOriginalDef(Pair<TCDefReferable, Integer> pair) {
    DefinitionProtos.Definition.ParameterOriginalDef.Builder builder = DefinitionProtos.Definition.ParameterOriginalDef.newBuilder();
    builder.setIndex(pair.proj2);
    builder.setDefinition(myCallTargetIndexProvider.getDefIndex(pair.proj1));
    return builder.build();
  }

  private DefinitionProtos.Definition.FunctionData writeFunctionDefinition(ExpressionSerialization defSerializer, FunctionDefinition definition) {
    DefinitionProtos.Definition.FunctionData.Builder builder = DefinitionProtos.Definition.FunctionData.newBuilder();

    builder.addAllStrictParameters(definition.getStrictParameters());
    builder.setHasEnclosingClass(definition.getEnclosingClass() != null);
    builder.addAllParam(defSerializer.writeParameters(definition.getParameters()));
    if (definition.getParametersTypecheckingOrder() != null) {
      builder.addAllParametersTypecheckingOrder(definition.getParametersTypecheckingOrder());
    }
    builder.addAllGoodThisParameters(definition.getGoodThisParameters());
    for (Definition.TypeClassParameterKind kind : definition.getTypeClassParameters()) {
      builder.addTypeClassParameters(writeTypeClassParameterKind(kind));
    }
    builder.addAllParametersLevels(writeParametersLevels(defSerializer, definition.getParametersLevels()));
    for (Definition recursiveDefinition : sorted(definition.getRecursiveDefinitions())) {
      builder.addRecursiveDefinition(myCallTargetIndexProvider.getDefIndex(recursiveDefinition));
    }
    if (definition.getResultType() != null) {
      builder.setType(defSerializer.writeExpr(definition.getResultType()));
    }
    if (definition.getResultTypeLevel() != null) {
      builder.setTypeLevel(defSerializer.writeExpr(definition.getResultTypeLevel()));
    }
    switch (definition.getBodyHiddenStatus()) {
      case NOT_HIDDEN -> builder.setBodyHiddenStatus(DefinitionProtos.Definition.FunctionData.HiddenStatus.NOT_HIDDEN);
      case HIDDEN -> builder.setBodyHiddenStatus(DefinitionProtos.Definition.FunctionData.HiddenStatus.HIDDEN);
      case REALLY_HIDDEN -> builder.setBodyHiddenStatus(DefinitionProtos.Definition.FunctionData.HiddenStatus.REALLY_HIDDEN);
    }
    DefinitionProtos.Definition.FunctionKind kind = switch (definition.getKind()) {
      case LEMMA -> definition.getReferable().getKind() == GlobalReferable.Kind.COCLAUSE_FUNCTION ? DefinitionProtos.Definition.FunctionKind.COCLAUSE_LEMMA : DefinitionProtos.Definition.FunctionKind.LEMMA;
      case SFUNC -> DefinitionProtos.Definition.FunctionKind.SFUNC;
      case TYPE -> DefinitionProtos.Definition.FunctionKind.TYPE;
      case INSTANCE -> DefinitionProtos.Definition.FunctionKind.INSTANCE;
      default -> definition.getReferable().getKind() == GlobalReferable.Kind.COCLAUSE_FUNCTION ? DefinitionProtos.Definition.FunctionKind.COCLAUSE : DefinitionProtos.Definition.FunctionKind.FUNC;
    };
    builder.setKind(kind);
    builder.setVisibleParameter(definition.getVisibleParameter());
    builder.setImplementedField(definition.getImplementedField() == null ? -1 : myCallTargetIndexProvider.getDefIndex(definition.getImplementedField()));
    if (definition.getAxiomImplementation() != null) {
      builder.setAxiomImplemented(true);
      for (FunctionDefinition axiom : sorted(definition.getAxiomImplementation())) {
        builder.addAxiomImplementation(myCallTargetIndexProvider.getDefIndex(axiom));
      }
    }
    if (definition.getReallyActualBody() != null) {
      builder.setBody(writeBody(defSerializer, definition.getReallyActualBody()));
    }

    return builder.build();
  }

  private DefinitionProtos.Definition.MetaData writeMetaDefinition(ExpressionSerialization defSerializer, MetaTopDefinition definition) {
    DefinitionProtos.Definition.MetaData.Builder builder = DefinitionProtos.Definition.MetaData.newBuilder();
    builder.addAllParam(defSerializer.writeParameters(definition.getParameters()));
    for (Boolean isTyped : definition.getTypedParameters()) {
      builder.addTypedParam(isTyped);
    }
    return builder.build();
  }

  private DefinitionProtos.Definition.DConstructorData writeDConstructor(ExpressionSerialization defSerializer, DConstructor definition) {
    DefinitionProtos.Definition.DConstructorData.Builder builder = DefinitionProtos.Definition.DConstructorData.newBuilder();
    builder.setFunction(writeFunctionDefinition(defSerializer, definition));
    builder.setNumberOfParameters(definition.getNumberOfParameters());
    if (definition.getPattern() != null) {
      builder.setPattern(writeDPattern(defSerializer, definition.getPattern()));
    }
    return builder.build();
  }

  private DefinitionProtos.Definition.DPattern writeDPattern(ExpressionSerialization defSerializer, ExpressionPattern pattern) {
    DefinitionProtos.Definition.DPattern.Builder builder = DefinitionProtos.Definition.DPattern.newBuilder();
    if (pattern instanceof BindingPattern) {
      builder.setBinding(defSerializer.writeBindingRef(((BindingPattern) pattern).getBinding()));
    } else if (pattern instanceof EmptyPattern) {
      throw new IllegalStateException("Empty pattern in defined constructor");
    } else if (pattern instanceof ConstructorExpressionPattern) {
      DefinitionProtos.Definition.DPattern.Constructor.Builder pBuilder = DefinitionProtos.Definition.DPattern.Constructor.newBuilder();
      pBuilder.setExpression(defSerializer.writeExpr(((ConstructorExpressionPattern) pattern).getDataExpression()));
      for (ExpressionPattern patternArgument : pattern.getSubPatterns()) {
        pBuilder.addPattern(writeDPattern(defSerializer, patternArgument));
      }
      builder.setConstructor(pBuilder.build());
    } else {
      throw new IllegalArgumentException();
    }
    return builder.build();
  }

  private DefinitionProtos.Body writeBody(ExpressionSerialization defSerializer, @NotNull Body body) {
    DefinitionProtos.Body.Builder bodyBuilder = DefinitionProtos.Body.newBuilder();
    if (body instanceof IntervalElim intervalElim) {
      DefinitionProtos.Body.IntervalElim.Builder intervalBuilder = DefinitionProtos.Body.IntervalElim.newBuilder();
      for (IntervalElim.CasePair pair : intervalElim.getCases()) {
        DefinitionProtos.Body.ExpressionPair.Builder pairBuilder = DefinitionProtos.Body.ExpressionPair.newBuilder();
        if (pair.proj1 != null) {
          pairBuilder.setLeft(defSerializer.writeExpr(pair.proj1));
        }
        if (pair.proj2 != null) {
          pairBuilder.setRight(defSerializer.writeExpr(pair.proj2));
        }
        pairBuilder.setDirected(pair.isDirected());
        intervalBuilder.addCase(pairBuilder);
      }
      if (intervalElim.getOtherwise() != null) {
        intervalBuilder.setOtherwise(defSerializer.writeElimBody(intervalElim.getOtherwise()));
      }
      bodyBuilder.setIntervalElim(intervalBuilder);
    } else if (body instanceof ElimBody) {
      bodyBuilder.setElimBody(defSerializer.writeElimBody((ElimBody) body));
    } else if (body instanceof Expression) {
      bodyBuilder.setExpression(defSerializer.writeExpr((Expression) body));
    } else {
      throw new IllegalStateException();
    }
    return bodyBuilder.build();
  }

  private DefinitionProtos.Referable writeReferable(Definition definition) {
    DefinitionProtos.Referable.Builder builder = DefinitionProtos.Referable.newBuilder();
    GlobalReferable referable = definition.getReferable();
    builder.setName(referable.textRepresentation());
    builder.setPrecedence(writePrecedence(referable.getPrecedence()));
    builder.setIndex(myCallTargetIndexProvider.getDefIndex(definition));
    String aliasName = referable.getAliasName();
    if (aliasName != null && !aliasName.isEmpty()) {
      builder.setAliasName(aliasName);
      builder.setAliasPrecedence(writePrecedence(referable.getAliasPrecedence()));
    }
    builder.setAccessModifier(writeAccessModifier(referable.getAccessModifier()));
    return builder.build();
  }

  static DefinitionProtos.AccessModifier writeAccessModifier(org.arend.term.group.AccessModifier mod) {
    return switch (mod) {
      case PUBLIC -> DefinitionProtos.AccessModifier.PUBLIC_ACCESS;
      case PROTECTED -> DefinitionProtos.AccessModifier.PROTECTED_ACCESS;
      case PRIVATE -> DefinitionProtos.AccessModifier.PRIVATE_ACCESS;
    };
  }

  static DefinitionProtos.Precedence writePrecedence(Precedence precedence) {
    DefinitionProtos.Precedence.Builder builder = DefinitionProtos.Precedence.newBuilder();
    switch (precedence.associativity) {
      case LEFT_ASSOC -> builder.setAssoc(DefinitionProtos.Precedence.Assoc.LEFT);
      case RIGHT_ASSOC -> builder.setAssoc(DefinitionProtos.Precedence.Assoc.RIGHT);
      case NON_ASSOC -> builder.setAssoc(DefinitionProtos.Precedence.Assoc.NON_ASSOC);
    }
    builder.setPriority(precedence.priority);
    builder.setInfix(precedence.isInfix);
    return builder.build();
  }

  @Override
  public int getDefIndex(@NotNull CoreDefinition definition) {
    if (!(definition instanceof Definition)) {
      throw new IllegalArgumentException();
    }
    return myCallTargetIndexProvider.getDefIndex((Definition) definition);
  }
}
