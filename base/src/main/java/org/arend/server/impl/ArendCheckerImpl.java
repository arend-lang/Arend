package org.arend.server.impl;

import org.arend.ext.ArendExtension;
import org.arend.ext.error.ErrorReporter;
import org.arend.ext.error.GeneralError;
import org.arend.ext.error.ListErrorReporter;
import org.arend.ext.module.LongName;
import org.arend.ext.module.ModulePath;
import org.arend.ext.module.ModuleLocation;
import org.arend.ext.util.Pair;
import org.arend.core.definition.Definition;
import org.arend.module.error.DefinitionNotFoundError;
import org.arend.module.error.ModuleNotFoundError;
import org.arend.naming.reference.GlobalReferable;
import org.arend.naming.reference.Referable;
import org.arend.naming.reference.TCDefReferable;
import org.arend.naming.resolving.CollectingResolverListener;
import org.arend.naming.resolving.visitor.DefinitionResolveNameVisitor;
import org.arend.naming.scope.Scope;
import org.arend.prelude.Prelude;
import org.arend.server.ArendChecker;
import org.arend.server.ProgressReporter;
import org.arend.term.concrete.Concrete;
import org.arend.term.concrete.ReplaceDataVisitor;
import org.arend.term.concrete.ReplaceTCRefVisitor;
import org.arend.term.group.ConcreteGroup;
import org.arend.term.group.ConcreteStatement;
import org.arend.typechecking.computation.*;
import org.arend.typechecking.instance.ArendInstances;
import org.arend.typechecking.order.Ordering;
import org.arend.typechecking.order.dependency.DependencyCollector;
import org.arend.typechecking.order.listener.CollectingOrderingListener;
import org.arend.typechecking.order.listener.TypecheckingOrderingListener;
import org.arend.typechecking.provider.ConcreteProvider;
import org.arend.typechecking.provider.SimpleConcreteProvider;
import org.arend.typechecking.visitor.ArendCheckerFactory;
import org.arend.util.ComputationInterruptedException;
import org.arend.util.TaskGraph;
import org.arend.ext.module.FullName;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.logging.Logger;

public class ArendCheckerImpl implements ArendChecker {
  private final ArendServerImpl myServer;
  private static final Logger myLogger = Logger.getLogger(ArendCheckerImpl.class.getName());
  private final List<? extends ModuleLocation> myModules;
  private boolean myInterrupted;
  private boolean myResolutionFailed;
  private Map<ModuleLocation, GroupData> myDependencies;
  private ConcreteProvider myConcreteProvider;
  private final ReentrantLock myTCDefLock = new ReentrantLock();

  public ArendCheckerImpl(ArendServerImpl server, List<? extends ModuleLocation> modules) {
    myServer = server;
    myModules = modules;
  }

  static Logger getLogger() {
    return myLogger;
  }

  private void withTCDefLock(Runnable runnable) {
    myTCDefLock.lock();
    try {
      runnable.run();
    } finally {
      myTCDefLock.unlock();
    }
  }

  private void invalidateDefinition(TCDefReferable definition) {
    withTCDefLock(() -> {
      Set<? extends TCDefReferable> updatedSet = myServer.getDependencyCollector().update(definition);
      myLogger.info(() -> "Updated definitions " + updatedSet);
      ComputationRunner.getCancellationIndicator().cancel(updatedSet);
      for (TCDefReferable updated : updatedSet) {
        myServer.getErrorService().resetDefinition(updated);
      }
    });
  }

  private Map<ModuleLocation, GroupData> getDependencies(@NotNull CancellationIndicator indicator) {
    if (myDependencies == null) {
      if (myInterrupted) return null;
      myDependencies = getDependencies(myModules, indicator);
      if (myDependencies == null) {
        myInterrupted = true;
      }
    }
    return myDependencies;
  }

  private Map<ModuleLocation, GroupData> getDependencies(List<? extends ModuleLocation> modules, CancellationIndicator indicator) {
    myLogger.info(() -> "Begin calculating dependencies for " + modules);

    try {
      Map<ModuleLocation, GroupData> groups = new HashMap<>();
      Deque<ModuleLocation> toVisit = new ArrayDeque<>();

      myServer.getRequester().runUnderReadLock(() -> {
        for (ModuleLocation module : modules) {
          indicator.checkCanceled();
          myServer.getRequester().requestModuleUpdate(myServer, module);
          toVisit.add(module);
        }

        synchronized (myServer) {
          while (!toVisit.isEmpty()) {
            indicator.checkCanceled();
            ModuleLocation module = toVisit.pop();
            GroupData groupData = myServer.getGroupData(module);
            if (groupData != null) {
              if (groups.putIfAbsent(module, groupData) != null) continue;
              for (ConcreteStatement statement : groupData.getRawGroup().statements()) {
                indicator.checkCanceled();
                if (statement.command() != null && statement.command().isImport()) {
                  ModuleLocation dependency = myServer.findModule(new ModulePath(statement.command().module().getPath()), module.getLibraryName(), module.getLocationKind() == ModuleLocation.LocationKind.TEST, true);
                  if (dependency != null) toVisit.add(dependency);
                }
              }
            }
          }

          for (Map.Entry<ModuleLocation, GroupData> entry : groups.entrySet()) {
            for (ConcreteStatement statement : entry.getValue().getRawGroup().statements()) {
              if (statement.command() != null && statement.command().isImport()) {
                myServer.addReverseDependencies(new ModulePath(statement.command().module().getPath()), entry.getKey());
              }
            }
          }

          for (Map.Entry<ModuleLocation, GroupData> entry : groups.entrySet()) {
            if (!entry.getValue().isTypingInfoUpToDate()) {
              entry.getValue().setTypingInfo(myServer.computeTypingInfo(entry.getKey(), entry.getValue().getRawGroup()));
              myLogger.info(() -> "Header of module '" + entry.getKey() + "' is resolved");
            }
          }
        }

        return null;
      });

      groups.computeIfAbsent(Prelude.MODULE_LOCATION, k -> myServer.getGroupData(Prelude.MODULE_LOCATION));

      myLogger.info(() -> "End calculating dependencies for " + modules);
      return groups;
    } catch (ComputationInterruptedException e) {
      myLogger.info(() -> "Calculating dependencies of " + modules + " is interrupted");
      return null;
    }
  }

  private ConcreteProvider resolveModules(@NotNull List<? extends @NotNull ModuleLocation> modules, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<ModuleLocation> progressReporter, @Nullable Map<ModuleLocation, GroupData> dependencies, boolean resolveDependencies) {
    if (dependencies == null) return null;
    if (modules.isEmpty()) return ConcreteProvider.EMPTY;
    try {
      myLogger.info(() -> "Begin resolving modules " + modules);

      Map<GlobalReferable, Concrete.GeneralDefinition> defMap = new HashMap<>();
      ConcreteProvider concreteProvider = new SimpleConcreteProvider(defMap);
      Collection<? extends ModuleLocation> currentModules = resolveDependencies ? dependencies.keySet() : modules;
      List<Pair<ModuleLocation,ConcreteGroup>> toResolve = new ArrayList<>();
      for (ModuleLocation module : currentModules) {
        GroupData groupData = dependencies.get(module);
        if (groupData != null) {
          Collection<DefinitionData> definitionData = groupData.getResolvedDefinitions();
          if (definitionData == null) {
            groupData.getRawGroup().traverseGroup(group -> {
              Concrete.ResolvableDefinition definition = group.definition();
              if (definition != null) {
                defMap.put(group.referable(), definition.accept(new ReplaceDataVisitor(true), null));
              }
            });
            toResolve.add(new Pair<>(module, groupData.getRawGroup()));
          } else {
            for (DefinitionData data : definitionData) {
              defMap.put(data.definition().getData(), data.definition());
            }
          }
        }
      }

      CollectingResolverListener resolverListener = new CollectingResolverListener(myServer.getRequester(), myServer.doCacheReferences());
      Map<ModuleLocation, ListErrorReporter> errorReporterMap = new HashMap<>();
      Map<ModuleLocation, Map<LongName, DefinitionData>> resolverResult = new HashMap<>();
      progressReporter.beginProcessing(toResolve.size());
      for (Pair<ModuleLocation, ConcreteGroup> pair : toResolve) {
        ModuleLocation module = pair.proj1;
        indicator.checkCanceled();
        progressReporter.beginItem(module);
        resolverListener.moduleLocation = module;
        ListErrorReporter listErrorReporter = new ListErrorReporter();
        errorReporterMap.put(module, listErrorReporter);
        Map<LongName, DefinitionData> definitionData = new LinkedHashMap<>();
        ArendExtension extension = myServer.getExtensionProvider().getArendExtension(module.getLibraryName());
        new DefinitionResolveNameVisitor(concreteProvider, myServer.getTypingInfo(), listErrorReporter, extension == null ? null : extension.getLiteralTypechecker(), resolverListener).resolveGroup(pair.proj2, myServer.getParentGroupScope(module, pair.proj2), new ArendInstances(), definitionData);
        resolverResult.put(module, definitionData);

        myLogger.info(() -> "Module '" + module + "' is resolved");
        progressReporter.endItem(pair.proj1);
      }

      boolean ok = myServer.getRequester().runUnderReadLock(() -> {
        ModuleLocation changedModule = findChanged(dependencies);
        if (changedModule != null) {
          myLogger.info(() -> "Version of " + changedModule + " changed; didn't resolve modules " + modules);
          return false;
        }

        for (ModuleLocation module : currentModules) {
          indicator.checkCanceled();
          GroupData groupData = dependencies.get(module);
          if (groupData != null) {
            CollectingResolverListener.ModuleCacheStructure cache = resolverListener.getCacheStructure(module);
            if (cache != null) {
              for (CollectingResolverListener.ResolvedReference resolvedReference : cache.cache()) {
                myServer.getRequester().addReference(resolvedReference.reference(), resolvedReference.referable());
              }
              for (ModulePath modulePath : cache.importedModules()) {
                ModuleLocation dependency = myServer.findModule(modulePath, module.getLibraryName(), module.getLocationKind() == ModuleLocation.LocationKind.TEST, false);
                if (dependency != null) {
                  myServer.getRequester().addModuleDependency(module, dependency);
                }
              }
            }
            ListErrorReporter reporter = errorReporterMap.get(module);
            if (reporter != null) {
              myServer.getErrorService().setResolverErrors(module, reporter.getErrorList());
            }

            Map<LongName, DefinitionData> definitionData = resolverResult.get(module);
            if (definitionData != null) {
              Map<LongName, DefinitionData> prevData = groupData.getPreviousDefinitions();
              if (prevData != null) {
                for (Map.Entry<LongName, DefinitionData> entry : prevData.entrySet()) {
                  DefinitionData newData = definitionData.get(entry.getKey());
                  boolean update;
                  if (newData != null) {
                    Map<Object, Consumer<Concrete.SourceNode>> updater = new HashMap<>();
                    for (GeneralError error : myServer.getErrorService().getTypecheckingErrors(entry.getValue().definition().getData())) {
                      Object cause = error.getCause();
                      if (cause != null) updater.put(cause, error::setCauseSourceNode);
                    }
                    update = !entry.getValue().compare(newData, updater);
                    if (!update && entry.getValue().definition().getData() != newData.definition().getData()) {
                      // The definition itself has not changed, but its referable was recreated
                      // (this happens when the previously resolved definitions are discarded, e.g.
                      // because the previous version of the module had resolver errors). The
                      // typechecking errors are stored under the old (now orphaned) referable, while
                      // the recreated referable will be typechecked from scratch. Drop the stale
                      // errors of the old referable to avoid duplicated/lingering errors.
                      myServer.getErrorService().resetDefinition(entry.getValue().definition().getData());
                    }
                    if (!update && !myServer.getErrorService().getTypecheckingErrors(entry.getValue().definition().getData()).isEmpty()) {
                      // The definition itself has not changed, but it still has typechecking errors.
                      // Such an error may have been caused by another definition that has since been
                      // fixed: e.g. a cascading "unsolved metavariable" error whose real cause was a
                      // different definition. The reverse-dependency edge that would normally trigger
                      // re-typechecking of this definition may be missing (typechecking was aborted by
                      // the error, so the dependency was never recorded). Force re-typechecking here so
                      // that stale errors disappear once their cause is fixed, even when the edit
                      // happens in another definition or module. If the error is genuine, it will be
                      // reported again during the following typechecking pass.
                      update = true;
                    }
                  } else {
                    update = true;
                  }
                  if (update) {
                    invalidateDefinition(entry.getValue().definition().getData());
                  }
                }
              }
              groupData.updateResolvedDefinitions(definitionData);
              myServer.getInstanceCache().addInstances(groupData, myServer.getTypingInfo());
              // Notify listeners that this module has been resolved
              myServer.notifyModuleResolved(module);
            } else if (groupData.takeErrorsRecheck()) {
              // A module imported by this one was updated without changing its interface, so this module
              // was not resolved again. Its definitions with typechecking errors are still rechecked since
              // their errors may be caused by the updated module (see the comment above).
              Collection<DefinitionData> resolvedDefinitions = groupData.getResolvedDefinitions();
              if (resolvedDefinitions != null) {
                for (DefinitionData data : resolvedDefinitions) {
                  if (!myServer.getErrorService().getTypecheckingErrors(data.definition().getData()).isEmpty()) {
                    invalidateDefinition(data.definition().getData());
                  }
                }
              }
            }
          }
        }
        return true;
      });

      if (!ok) return null;
      myLogger.info(() -> "End resolving modules " + modules);
      return concreteProvider;
    } catch (ComputationInterruptedException e) {
      myLogger.info(() -> "Resolving of modules " + modules + " is interrupted");
      return null;
    }
  }

  @Override
  public void resolveModules(@NotNull CancellationIndicator indicator, @NotNull ProgressReporter<ModuleLocation> progressReporter) {
    resolveModules(myModules, indicator, progressReporter, getDependencies(indicator), false);
  }

  private ConcreteProvider getConcreteProvider(@NotNull CancellationIndicator indicator, @NotNull ProgressReporter<ModuleLocation> progressReporter) {
    if (myConcreteProvider == null && !myResolutionFailed) {
      myConcreteProvider = resolveModules(myModules, indicator, progressReporter, getDependencies(indicator), true);
      // The result is discarded if a module was changed or the computation was interrupted.
      // There is no point in resolving modules again since the change triggers a new check.
      if (myConcreteProvider == null) myResolutionFailed = true;
    }
    return myConcreteProvider;
  }

  @Override
  public void resolveAll(@NotNull CancellationIndicator indicator, @NotNull ProgressReporter<ModuleLocation> progressReporter) {
    getConcreteProvider(indicator, progressReporter);
  }

  @Override
  public int typecheck(@Nullable List<FullName> definitions, @NotNull ErrorReporter errorReporter, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter) {
    return typecheck(definitions, null, null, errorReporter, indicator, progressReporter, 1);
  }

  @Override
  public int typecheck(@Nullable List<FullName> definitions, @NotNull ErrorReporter errorReporter, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter, int numberOfThreads) {
    return typecheck(definitions, null, null, errorReporter, indicator, progressReporter, numberOfThreads);
  }

  @Override
  public int typecheck(@Nullable FullName definition, @NotNull ArendCheckerFactory checkerFactory, @Nullable Map<TCDefReferable, TCDefReferable> renamed, @NotNull ErrorReporter errorReporter, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter) {
    return typecheck(Collections.singletonList(definition), checkerFactory, renamed, errorReporter, indicator, progressReporter, 1);
  }

  private static Concrete.ResolvableDefinition copyDefinition(Concrete.ResolvableDefinition definition, Map<TCDefReferable, TCDefReferable> renamed) {
    return definition.accept(new ReplaceTCRefVisitor(renamed), null);
  }

  private static void addOwner(TCDefReferable referable, int index, ConcreteProvider concreteProvider, Map<TCDefReferable, Integer> owners) {
    if (owners.putIfAbsent(referable, index) == null && concreteProvider.getConcrete(referable) instanceof Concrete.ResolvableDefinition definition) {
      for (TCDefReferable usedDefinition : definition.getUsedDefinitions()) {
        addOwner(usedDefinition, index, concreteProvider, owners);
      }
    }
  }

  /**
   * Typechecks collected definitions in several threads.
   * Every definition (or a group of mutually recursive ones) is checked by its own listener after all of its dependencies.
   * The listeners share only thread-safe collections and data that is not modified during typechecking.
   *
   * @param allListeners    listeners that are used will be added to this list.
   * @return elements that were typechecked. Some of them may be missing only if the computation was cancelled.
   */
  private List<CollectingOrderingListener.Element> typecheckInParallel(CollectingOrderingListener collector, Ordering ordering, ConcreteProvider concreteProvider, DependencyCollector dependencyCollector, ErrorReporter errorReporter, Map<TCDefReferable, Set<TCDefReferable>> usedInstances, TypecheckingCancellationIndicator indicator, ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter, int numberOfThreads, List<TypecheckingOrderingListener> allListeners) {
    List<List<CollectingOrderingListener.Element>> parts = collector.getParts();
    Map<TCDefReferable, Integer> owners = new HashMap<>();
    for (int i = 0; i < parts.size(); i++) {
      for (CollectingOrderingListener.Element element : parts.get(i)) {
        for (Concrete.ResolvableDefinition definition : element.getAllDefinitions()) {
          addOwner(definition.getData(), i, concreteProvider, owners);
        }
      }
    }

    List<Set<Integer>> dependencies = new ArrayList<>(parts.size());
    for (int i = 0; i < parts.size(); i++) {
      Set<Integer> partDependencies = new HashSet<>();
      for (CollectingOrderingListener.Element element : parts.get(i)) {
        for (Concrete.ResolvableDefinition definition : element.getAllDefinitions()) {
          for (TCDefReferable dependency : ordering.getDependencies().getOrDefault(definition.getData(), Collections.emptyList())) {
            Integer owner = owners.get(dependency);
            if (owner != null && owner != i) partDependencies.add(owner);
          }
        }
      }
      dependencies.add(partDependencies);
    }

    // Some instances are not dependencies: they are used only if they are already typechecked.
    // To get the same result as in a single thread, wait for the preceding ones and ignore the rest.
    Map<TCDefReferable, List<TCDefReferable>> instanceDependencies = new HashMap<>();
    for (Map.Entry<TCDefReferable, List<TCDefReferable>> entry : ordering.getInstanceDependencies().entrySet()) {
      Integer index = owners.get(entry.getKey());
      if (index == null) continue;
      List<TCDefReferable> instances = new ArrayList<>(entry.getValue().size());
      for (TCDefReferable instance : entry.getValue()) {
        Integer owner = owners.get(instance);
        if (owner == null || owner <= index) instances.add(instance);
        if (owner != null && owner < index) dependencies.get(index).add(owner);
      }
      instanceDependencies.put(entry.getKey(), instances);
    }

    TaskGraph graph = new TaskGraph();
    boolean[] finished = new boolean[parts.size()];
    List<ListErrorReporter> errorReporters = new ArrayList<>(parts.size());
    List<TypecheckingOrderingListener> listeners = new ArrayList<>(parts.size());
    for (int i = 0; i < parts.size(); i++) {
      ListErrorReporter partErrorReporter = new ListErrorReporter();
      errorReporters.add(partErrorReporter);
      TypecheckingOrderingListener listener = new TypecheckingOrderingListener(ArendCheckerFactory.DEFAULT, myServer.getInstanceScopeProvider(), instanceDependencies, concreteProvider, partErrorReporter, dependencyCollector, new GroupComparator(myDependencies), myServer.getExtensionProvider(), myServer.getRequester(), myServer.doClearLemmas());
      listener.setUsedInstancesCollector(usedInstances);
      listeners.add(listener);
      int index = i;
      graph.addTask(dependencies.get(i), () -> {
        for (CollectingOrderingListener.Element element : parts.get(index)) {
          indicator.checkCanceled();
          int errorsBefore = partErrorReporter.getErrorList().size();
          progressReporter.beginItem(element.getAllDefinitions());
          element.feedTo(listener);
          progressReporter.endItem(element.getAllDefinitions(), getErrorsSince(partErrorReporter, errorsBefore));
        }
        finished[index] = true;
      });
    }

    allListeners.addAll(listeners);
    try {
      graph.run(numberOfThreads, "arend-typechecker");
    } catch (ComputationInterruptedException e) {
      if (indicator.isInvalidated()) throw e;
    }

    List<CollectingOrderingListener.Element> result = new ArrayList<>();
    for (int i = 0; i < parts.size(); i++) {
      if (finished[i]) {
        result.addAll(parts.get(i));
        errorReporters.get(i).reportTo(errorReporter);
      } else {
        listeners.get(i).computationInterrupted();
      }
    }
    return result;
  }

  private int typecheck(@Nullable List<FullName> definitions, @Nullable ArendCheckerFactory checkerFactory, @Nullable Map<TCDefReferable, TCDefReferable> renamed, @NotNull ErrorReporter errorReporter, @NotNull CancellationIndicator indicator, @NotNull ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter, int numberOfThreads) {
    myLogger.info(() -> definitions == null ? "Begin typechecking definitions in " + myModules : "Begin typechecking definitions " + definitions);

    if (checkerFactory != null && definitions == null) {
      throw new IllegalArgumentException();
    }

    ConcreteProvider concreteProvider = getConcreteProvider(indicator, ProgressReporter.empty());
    if (concreteProvider == null) {
      myServer.notifyTypecheckingFinished();
      return 0;
    }

    try {
      List<Concrete.ResolvableDefinition> concreteDefinitions = definitions == null ? null : new ArrayList<>();
      Set<TCDefReferable> concreteReferences = definitions == null || checkerFactory == null ? null : new HashSet<>();
      if (definitions != null) {
        for (FullName definition : definitions) {
          if (definition.module == null) {
            errorReporter.report(new DefinitionNotFoundError(definition));
            continue;
          }

          GroupData groupData = myDependencies.get(definition.module);
          if (groupData != null) {
            Referable ref = Scope.resolveName(groupData.getFileScope(), definition.longName.toList());
            Concrete.GeneralDefinition def = ref instanceof GlobalReferable ? myConcreteProvider.getConcrete((GlobalReferable) ref) : null;
            if (def instanceof Concrete.ResolvableDefinition cDef) {
              if (checkerFactory != null) {
                cDef = copyDefinition(cDef, renamed);
                concreteReferences.add(cDef.getData());
              }
              concreteDefinitions.add(cDef);
            } else {
              errorReporter.report(new DefinitionNotFoundError(definition));
            }
          } else {
            errorReporter.report(new ModuleNotFoundError(definition.module.getModulePath()));
          }
        }
      }

      if (!Prelude.isInitialized()) {
        GroupData prelude = myDependencies.get(Prelude.MODULE_LOCATION);
        new Prelude.PreludeTypechecking(concreteProvider).typecheckDefinitions(prelude.getResolvedDefinitions().stream().map(DefinitionData::definition).toList(), UnstoppableCancellationIndicator.INSTANCE);
        Prelude.initialize(prelude.getRawGroup());
      }

      DependencyCollector dependencyCollector = new DependencyCollector(myServer);
      CollectingOrderingListener collector = new CollectingOrderingListener();
      Ordering ordering = new Ordering(myServer.getInstanceScopeProvider(), concreteProvider, collector, dependencyCollector, new GroupComparator(myDependencies));

      TypecheckingCancellationIndicator typecheckingIndicator = new TypecheckingCancellationIndicator(indicator);
      new BooleanComputationRunner().run(typecheckingIndicator, () -> {
        myLogger.info(() -> "<Lock> Typechecking of definitions " + (definitions == null ? "in " + myModules : definitions));

        withTCDefLock(() -> {
          if (concreteDefinitions == null) {
            List<ConcreteGroup> groups = new ArrayList<>(myModules.size());
            for (ModuleLocation module : myModules) {
              GroupData groupData = myDependencies.get(module);
              if (groupData != null) groups.add(groupData.getRawGroup());
            }
            ordering.orderModules(groups);
          } else {
            for (Concrete.ResolvableDefinition definition : concreteDefinitions) {
              ordering.order(definition);
            }
          }
          typecheckingIndicator.setElements(collector.getElements());
        });

        if (!collector.isEmpty()) {
          myLogger.info(() -> "Collected definitions (" + collector.getElements().size() + ") for " + (definitions == null ? myModules : definitions));

          ListErrorReporter listErrorReporter = new ListErrorReporter();
          TypecheckingOrderingListener dependencyTypechecker = new TypecheckingOrderingListener(ArendCheckerFactory.DEFAULT, myServer.getInstanceScopeProvider(), ordering.getInstanceDependencies(), concreteProvider, listErrorReporter, dependencyCollector, new GroupComparator(myDependencies), myServer.getExtensionProvider(), myServer.getRequester(), myServer.doClearLemmas());
          TypecheckingOrderingListener typechecker = checkerFactory == null ? dependencyTypechecker : new TypecheckingOrderingListener(checkerFactory, myServer.getInstanceScopeProvider(), ordering.getInstanceDependencies(), concreteProvider, listErrorReporter, dependencyCollector, new GroupComparator(myDependencies), myServer.getExtensionProvider(), myServer.getRequester(), myServer.doClearLemmas());

          // A custom checker (the IDE's expression actions) typechecks renamed copies, whose instance
          // choices belong to no real definition, so it does not record. The dependencies it needs
          // are real definitions typechecked for good, and they do: left unrecorded, they would
          // stay so, since nothing typechecks them again.
          Map<TCDefReferable, Set<TCDefReferable>> usedInstances = new ConcurrentHashMap<>();
          dependencyTypechecker.setUsedInstancesCollector(usedInstances);
          List<CollectingOrderingListener.Element> recordedElements = new ArrayList<>();
          List<TypecheckingOrderingListener> listeners = new ArrayList<>(List.of(dependencyTypechecker, typechecker));
          boolean inParallel = checkerFactory == null && numberOfThreads > 1 && collector.getElements().size() > 1;

          try {
            progressReporter.beginProcessing(collector.getElements().stream().map(CollectingOrderingListener.Element::getAllDefinitions).toList());
            if (inParallel) {
              recordedElements.addAll(typecheckInParallel(collector, ordering, concreteProvider, dependencyCollector, listErrorReporter, usedInstances, typecheckingIndicator, progressReporter, numberOfThreads, listeners));
            } else for (CollectingOrderingListener.Element element : collector.getElements()) {
              typecheckingIndicator.checkCanceled();
              int errorsBefore = listErrorReporter.getErrorList().size();
              progressReporter.beginItem(element.getAllDefinitions());

              if (checkerFactory == null) {
                element.feedTo(typechecker);
                recordedElements.add(element);
              } else {
                boolean found = false;
                List<? extends Concrete.ResolvableDefinition> allDefinitions = element.getAllDefinitions();
                for (Concrete.ResolvableDefinition definition : allDefinitions) {
                  if (concreteReferences.contains(definition.getData())) {
                    found = true;
                    break;
                  }
                }

                if (found) {
                  List<Concrete.ResolvableDefinition> newDefinitions = new ArrayList<>(allDefinitions.size());
                  for (Concrete.ResolvableDefinition definition : allDefinitions) {
                    newDefinitions.add(concreteReferences.contains(definition.getData()) ? definition : copyDefinition(definition, renamed));
                  }
                  element.replace(newDefinitions).feedTo(typechecker);
                  break;
                } else {
                  element.feedTo(dependencyTypechecker);
                  recordedElements.add(element);
                }
              }

              progressReporter.endItem(element.getAllDefinitions(), getErrorsSince(listErrorReporter, errorsBefore));
            }

            // Only in parallel mode some elements may be missing, and only if the computation was cancelled
            List<CollectingOrderingListener.Element> checkedElements = inParallel ? recordedElements : collector.getElements();
            withTCDefLock(() -> {
              if (inParallel) {
                if (typecheckingIndicator.isInvalidated()) throw new ComputationInterruptedException();
              } else {
                typecheckingIndicator.checkCanceled();
              }
              if (checkerFactory == null) {
                // Drop the previously stored typechecking errors before re-reporting the fresh ones,
                // so that stale errors that are no longer produced (e.g. an error that disappeared
                // once the code was fixed, possibly after being broken and restored) do not linger in
                // the error map. Errors that are still present are reported again right afterwards.
                if (definitions == null) {
                  // Whole-module typechecking: in every module that has at least one definition
                  // re-typechecked in this run, clear the errors of the re-typechecked definitions and
                  // also the errors stored under referables that are not part of the resolved
                  // definitions (e.g. auxiliary definitions generated by metas during typechecking, or
                  // orphaned referables), which the resolution phase cannot reset. The errors of the
                  // resolved definitions that are not re-typechecked here are kept: a module may be
                  // typechecked piecemeal, as a dependency of several other modules, and the errors of
                  // its definitions checked by an earlier run would otherwise be lost, since those
                  // definitions are up-to-date and are not reported again. Stale errors of such
                  // definitions are handled during resolution (they are forced to be re-typechecked).
                  // Modules whose definitions are all up-to-date (nothing in the collector) keep their
                  // errors untouched.
                  Set<ModuleLocation> modulesToClear = new HashSet<>();
                  Set<TCDefReferable> retypechecked = new HashSet<>();
                  for (CollectingOrderingListener.Element element : checkedElements) {
                    for (Concrete.ResolvableDefinition definition : element.getAllDefinitions()) {
                      retypechecked.add(definition.getData());
                      ModuleLocation module = definition.getData().getLocation();
                      if (module != null) modulesToClear.add(module);
                    }
                  }
                  for (ModuleLocation module : modulesToClear) {
                    GroupData groupData = myDependencies.get(module);
                    if (groupData == null) groupData = myServer.getGroupData(module);
                    Collection<DefinitionData> resolved = groupData == null ? null : groupData.getResolvedDefinitions();
                    if (resolved == null) {
                      myServer.getErrorService().clearTypecheckingErrors(module);
                    } else {
                      Set<TCDefReferable> keep = new HashSet<>();
                      for (DefinitionData definitionData : resolved) {
                        TCDefReferable referable = definitionData.definition().getData();
                        if (!retypechecked.contains(referable)) keep.add(referable);
                      }
                      myServer.getErrorService().clearTypecheckingErrors(module, keep);
                    }
                  }
                } else {
                  // Targeted typechecking of specific definitions: only reset the definitions that
                  // are actually re-typechecked, to avoid dropping errors of other definitions in
                  // the same module that are not re-checked in this run.
                  for (CollectingOrderingListener.Element element : checkedElements) {
                    for (Concrete.ResolvableDefinition definition : element.getAllDefinitions()) {
                      myServer.getErrorService().resetDefinition(definition.getData());
                    }
                  }
                }
              }
              // a definition that picked nothing still has a recorded set, so that "used none" can
              // be told apart from "never recorded" -- but only one the recording listener checked:
              // what a custom checker saw, or never reached, was not recorded and must not look it
              for (CollectingOrderingListener.Element element : recordedElements) {
                for (Concrete.ResolvableDefinition definition : element.getAllDefinitions()) {
                  usedInstances.putIfAbsent(definition.getData(), Collections.emptySet());
                }
              }
              for (Map.Entry<TCDefReferable, Set<TCDefReferable>> entry : usedInstances.entrySet()) {
                Definition typechecked = entry.getKey().getTypechecked();
                if (typechecked != null) typechecked.setUsedInstances(Set.copyOf(entry.getValue()));
              }
              listErrorReporter.reportTo(myServer.getErrorService());
              dependencyCollector.copyTo(myServer.getDependencyCollector());
            });

            myLogger.info(() -> "<Unlock> Typechecking of definitions (" + collector.getElements().size() + ") " + (definitions == null ? "in " + myModules : definitions) + " is commited");
          } catch (Exception | StackOverflowError e) {
            for (TypecheckingOrderingListener listener : listeners) {
              listener.computationInterrupted();
            }
            myLogger.info(() -> "<Unlock> Typechecking of definitions (" + collector.getElements().size() + ") " + (definitions == null ? "in " + myModules : definitions) + " is interrupted");
            throw e;
          }
        }

        return true;
      });

      myLogger.info(() -> "End typechecking definitions (" + collector.getElements().size() + ") " + (definitions == null ? "in " + myModules : definitions));
      return collector.getElements().size();
    } finally {
      myServer.notifyTypecheckingFinished();
    }
  }

  private static List<GeneralError> getErrorsSince(ListErrorReporter errorReporter, int start) {
    List<GeneralError> errors = errorReporter.getErrorList();
    return List.copyOf(errors.subList(start, errors.size()));
  }

  private ModuleLocation findChanged(Map<ModuleLocation, GroupData> modules) {
    for (Map.Entry<ModuleLocation, GroupData> entry : modules.entrySet()) {
      GroupData groupData = myServer.getGroupData(entry.getKey());
      if (groupData == null || !groupData.isReadOnly() && groupData.getTimestamp() != entry.getValue().getTimestamp()) {
        return entry.getKey();
      }
    }
    return null;
  }
}
