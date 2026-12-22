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
import org.arend.naming.reference.LocatedReferable;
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
import java.util.concurrent.atomic.AtomicInteger;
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
  private long myResolvedStamp;

  public ArendCheckerImpl(ArendServerImpl server, List<? extends ModuleLocation> modules) {
    myServer = server;
    myModules = modules;
  }

  static Logger getLogger() {
    return myLogger;
  }

  private void invalidateDefinition(TCDefReferable definition) {
    TypecheckingJobs jobs = myServer.getTypecheckingJobs();
    jobs.withLock(() -> {
      Set<? extends TCDefReferable> updatedSet = myServer.getDependencyCollector().update(definition);
      myLogger.info(() -> "Updated definitions " + updatedSet);
      jobs.invalidate(updatedSet);
      for (TCDefReferable updated : updatedSet) {
        myServer.getErrorService().resetDefinition(updated);
      }
      return null;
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
        myResolvedStamp = myServer.getTypecheckingJobs().getStamp();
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

  private static void addOwner(TCDefReferable referable, int index, ConcreteProvider concreteProvider, Map<TCDefReferable, Integer> owners, Set<TCDefReferable> definitions) {
    if (owners.putIfAbsent(referable, index) != null) return;
    definitions.add(referable);
    if (concreteProvider.getConcrete(referable) instanceof Concrete.ResolvableDefinition definition) {
      for (TCDefReferable usedDefinition : definition.getUsedDefinitions()) {
        addOwner(usedDefinition, index, concreteProvider, owners, definitions);
      }
    }
  }

  /**
   * Orders and claims definitions that are not typechecked yet, and typechecks them.
   *
   * <p>Every definition (or a group of mutually recursive ones) is checked by its own listener after all of its dependencies.
   * The listeners share only thread-safe collections and data that is not modified during typechecking.
   * The results are committed as soon as they are ready, so that they can be used by other jobs.
   */
  private class Round {
    private class Part {
      final List<CollectingOrderingListener.Element> elements;
      final Set<TCDefReferable> definitions = new LinkedHashSet<>(); // together with used ones
      final ListErrorReporter errorReporter = new ListErrorReporter();
      final Map<TCDefReferable, Set<TCDefReferable>> usedInstances = new ConcurrentHashMap<>();
      final DependencyCollector dependencyCollector = new DependencyCollector(myServer);
      TypecheckingOrderingListener listener;
      TypecheckingJobs.Claim claim; // null if the part is checked by a custom checker
      volatile boolean committed;
      volatile boolean released;

      Part(List<CollectingOrderingListener.Element> elements) {
        this.elements = elements;
      }
    }

    final List<Concrete.ResolvableDefinition> requested; // null means all definitions of modules
    final ArendCheckerFactory checkerFactory;
    final Set<TCDefReferable> concreteReferences;
    final Map<TCDefReferable, TCDefReferable> renamed;
    final TypecheckingCancellationIndicator indicator;
    final TypecheckingJobs.Job job;
    final Set<ModuleLocation> visitedModules;

    final TypecheckingJobs jobs = myServer.getTypecheckingJobs();
    final TaskGraph graph = new TaskGraph();
    final Set<TypecheckingJobs.Claim> awaited = ConcurrentHashMap.newKeySet();
    List<Part> parts = List.of();
    Map<ModuleLocation, Map<LocatedReferable, List<GeneralError>>> staleErrors = new HashMap<>();
    long stamp;
    volatile boolean incomplete;
    final AtomicInteger checked = new AtomicInteger();

    Round(List<Concrete.ResolvableDefinition> requested, ArendCheckerFactory checkerFactory, Set<TCDefReferable> concreteReferences, Map<TCDefReferable, TCDefReferable> renamed, TypecheckingCancellationIndicator indicator, TypecheckingJobs.Job job, Set<ModuleLocation> visitedModules) {
      this.requested = requested;
      this.checkerFactory = checkerFactory;
      this.concreteReferences = concreteReferences;
      this.renamed = renamed;
      this.indicator = indicator;
      this.job = job;
      this.visitedModules = visitedModules;
    }

    /**
     * @return true if some of the definitions were not checked because another job released its claims, so another round is required.
     */
    boolean run(ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter, boolean firstRound, int numberOfThreads) {
      try {
        jobs.withOrderingLock(() -> {
          prepare(progressReporter);
          return null;
        });
        if (firstRound && !parts.isEmpty()) {
          progressReporter.beginProcessing(parts.stream().flatMap(part -> part.elements.stream()).map(CollectingOrderingListener.Element::getAllDefinitions).toList());
        }
        if (numberOfThreads > 1) {
          graph.run(numberOfThreads, "arend-typechecker", job);
        } else {
          graph.runInCurrentThread(job);
        }
        return incomplete;
      } finally {
        for (Part part : parts) {
          if (!part.committed) release(part);
        }
        // Errors are stored when they are found, but reporters receive them in the order of definitions
        for (Part part : parts) {
          if (part.committed) part.errorReporter.getErrorList().forEach(myServer.getErrorService()::notifyReporters);
        }
      }
    }

    private void prepare(ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter) {
      while (true) {
        indicator.checkCanceled();
        stamp = jobs.getStamp();
        Map<TCDefReferable, TypecheckingJobs.Claim> claimed = new HashMap<>();
        DependencyCollector dependencyCollector = new DependencyCollector(myServer);
        CollectingOrderingListener collector = new CollectingOrderingListener();
        Ordering ordering = new Ordering(myServer.getInstanceScopeProvider(), myConcreteProvider, collector, dependencyCollector, new GroupComparator(myDependencies));
        ordering.setExcluded(ref -> {
          // The claim may disappear at any moment, but the definition was not checked when it was ordered
          if (claimed.containsKey(ref)) return true;
          TypecheckingJobs.Claim claim = jobs.getClaim(ref);
          if (claim == null) return false;
          claimed.put(ref, claim);
          return true;
        });

        if (requested == null) {
          List<ConcreteGroup> groups = new ArrayList<>(myModules.size());
          for (ModuleLocation module : myModules) {
            GroupData groupData = myDependencies.get(module);
            if (groupData != null) groups.add(groupData.getRawGroup());
          }
          ordering.orderModules(groups);
        } else {
          for (Concrete.ResolvableDefinition definition : requested) {
            ordering.order(definition);
          }
        }

        boolean ok = jobs.withLock(() -> {
          // If something was invalidated in the meantime, then some of the dependencies may be missing
          if (jobs.getStamp() != stamp) return false;
          claimDefinitions(collector, ordering, claimed, dependencyCollector, progressReporter);
          return true;
        });
        if (ok) return;
      }
    }

    private void claimDefinitions(CollectingOrderingListener collector, Ordering ordering, Map<TCDefReferable, TypecheckingJobs.Claim> claimed, DependencyCollector dependencyCollector, ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter) {
      List<Part> parts = new ArrayList<>();
      int customPart = -1;
      for (List<CollectingOrderingListener.Element> elements : collector.getParts()) {
        CollectingOrderingListener.Element custom = checkerFactory == null ? null : findCustom(elements);
        if (custom == null) {
          parts.add(new Part(elements));
        } else {
          // Nothing depends on the definition checked by a custom checker, so the rest is not needed
          customPart = parts.size();
          parts.add(new Part(List.of(custom)));
          break;
        }
      }

      Map<TCDefReferable, Integer> owners = new HashMap<>();
      Set<TCDefReferable> jobDefinitions = new HashSet<>();
      for (int i = 0; i < parts.size(); i++) {
        Part part = parts.get(i);
        for (CollectingOrderingListener.Element element : part.elements) {
          for (Concrete.ResolvableDefinition definition : element.getAllDefinitions()) {
            if (i == customPart) {
              part.definitions.add(definition.getData());
            } else {
              addOwner(definition.getData(), i, myConcreteProvider, owners, part.definitions);
            }
          }
        }
        jobDefinitions.addAll(part.definitions);
      }

      // Definitions may have been changed after they were resolved. The change triggers a new check, so these ones are not needed.
      if (jobs.isInvalidatedSince(jobDefinitions, myResolvedStamp)) {
        indicator.cancel();
        throw new ComputationInterruptedException();
      }

      List<TypecheckingJobs.Claim> ownClaims = new ArrayList<>();
      List<Set<TypecheckingJobs.Claim>> externalDependencies = new ArrayList<>(parts.size());
      GroupComparator comparator = new GroupComparator(myDependencies);
      for (int i = 0; i < parts.size(); i++) {
        Part part = parts.get(i);
        Set<Integer> dependencies = new HashSet<>();
        Set<TypecheckingJobs.Claim> external = new HashSet<>();
        for (CollectingOrderingListener.Element element : part.elements) {
          for (Concrete.ResolvableDefinition definition : element.getAllDefinitions()) {
            for (TCDefReferable dependency : ordering.getDependencies().getOrDefault(definition.getData(), Collections.emptyList())) {
              Integer owner = owners.get(dependency);
              if (owner != null) {
                if (owner != i) dependencies.add(owner);
              } else {
                TypecheckingJobs.Claim claim = claimed.get(dependency);
                if (claim != null) external.add(claim);
              }
            }
          }
        }

        // Some instances are not dependencies: they are used only if they are already typechecked.
        // To get the same result as in a single thread, wait for the preceding ones and ignore the rest.
        // The same applies to instances that are being checked by other jobs.
        Map<TCDefReferable, List<TCDefReferable>> instanceDependencies = new HashMap<>();
        for (TCDefReferable definition : part.definitions) {
          List<TCDefReferable> allInstances = ordering.getInstanceDependencies().get(definition);
          if (allInstances == null) continue;
          List<TCDefReferable> instances = new ArrayList<>(allInstances.size());
          for (TCDefReferable instance : allInstances) {
            Integer owner = owners.get(instance);
            if (owner != null) {
              if (owner <= i) instances.add(instance);
              if (owner < i) dependencies.add(owner);
            } else {
              TypecheckingJobs.Claim claim = jobs.getClaim(instance);
              if (claim != null) external.add(claim);
              if (claim != null || instance.isTypechecked()) instances.add(instance);
            }
          }
          instanceDependencies.put(definition, instances);
        }

        ArendCheckerFactory factory = i == customPart ? checkerFactory : ArendCheckerFactory.DEFAULT;
        part.listener = new TypecheckingOrderingListener(factory, myServer.getInstanceScopeProvider(), instanceDependencies, myConcreteProvider, part.errorReporter, part.dependencyCollector, comparator, myServer.getExtensionProvider(), myServer.getRequester(), myServer.doClearLemmas());
        // A custom checker (the IDE's expression actions) typechecks renamed copies, whose instance
        // choices belong to no real definition, so it does not record. The dependencies it needs
        // are real definitions typechecked for good, and they do: left unrecorded, they would
        // stay so, since nothing typechecks them again.
        if (i != customPart) part.listener.setUsedInstancesCollector(part.usedInstances);

        int index = graph.addTask(dependencies, () -> check(part, progressReporter), () -> {
          incomplete = true;
          release(part);
        });
        if (i != customPart) {
          part.claim = new TypecheckingJobs.Claim(part.definitions, () -> graph.prioritize(index));
          ownClaims.add(part.claim);
        }
        externalDependencies.add(external);
      }

      // From now on, other jobs may wait for this one
      this.parts = parts;
      dependencyCollector.copyTo(myServer.getDependencyCollector());
      if (requested == null) {
        staleErrors = getStaleErrors(parts);
      }
      indicator.setDefinitions(jobDefinitions);
      for (TypecheckingJobs.Claim claim : ownClaims) {
        jobs.addClaim(claim);
      }

      // Requested definitions may be claimed by other jobs, so wait for all of them, not only for dependencies
      awaited.addAll(claimed.values());
      List<Runnable> actions = new ArrayList<>();
      for (TypecheckingJobs.Claim claim : awaited) {
        waitFor(graph.addTask(Collections.emptyList(), checked::incrementAndGet, () -> incomplete = true), claim, actions);
      }
      for (int i = 0; i < parts.size(); i++) {
        for (TypecheckingJobs.Claim claim : externalDependencies.get(i)) {
          waitFor(i, claim, actions);
        }
      }
      actions.forEach(Runnable::run);

      myLogger.info(() -> "Collected definitions (" + collector.getElements().size() + ") for " + myModules + "; waiting for other computations: " + awaited.size());
    }

    private void waitFor(int task, TypecheckingJobs.Claim claim, List<Runnable> actions) {
      graph.addExternalDependency(task);
      actions.add(() -> {
        claim.prioritize();
        claim.onFinished(ok -> graph.finishExternalDependency(task, ok));
      });
    }

    private CollectingOrderingListener.Element findCustom(List<CollectingOrderingListener.Element> elements) {
      for (CollectingOrderingListener.Element element : elements) {
        List<? extends Concrete.ResolvableDefinition> definitions = element.getAllDefinitions();
        if (definitions.stream().noneMatch(definition -> concreteReferences.contains(definition.getData()))) continue;
        List<Concrete.ResolvableDefinition> newDefinitions = new ArrayList<>(definitions.size());
        for (Concrete.ResolvableDefinition definition : definitions) {
          newDefinitions.add(concreteReferences.contains(definition.getData()) ? definition : copyDefinition(definition, renamed));
        }
        return element.replace(newDefinitions);
      }
      return null;
    }

    /**
     * Whole-module typechecking also clears the errors stored under referables that are not part of the resolved
     * definitions (e.g. auxiliary definitions generated by metas during typechecking, or orphaned referables),
     * which the resolution phase cannot reset. The errors of the resolved definitions that are not re-typechecked
     * are kept: a module may be typechecked piecemeal, as a dependency of several other modules, and these
     * definitions are up-to-date and are not reported again. Stale errors of such definitions are handled during
     * resolution (they are forced to be re-typechecked).
     *
     * @return errors that should be removed when the first definition of the module is checked.
     */
    private Map<ModuleLocation, Map<LocatedReferable, List<GeneralError>>> getStaleErrors(List<Part> parts) {
      Set<ModuleLocation> modules = new HashSet<>();
      for (Part part : parts) {
        for (TCDefReferable definition : part.definitions) {
          ModuleLocation module = definition.getLocation();
          if (module != null && !visitedModules.contains(module)) modules.add(module);
        }
      }
      visitedModules.addAll(modules);

      Map<ModuleLocation, Set<LocatedReferable>> resolved = new HashMap<>();
      return myServer.getErrorService().getTypecheckingErrors(modules, ref -> resolved.computeIfAbsent(ref.getLocation(), module -> {
        GroupData groupData = myDependencies.get(module);
        if (groupData == null) groupData = module == null ? null : myServer.getGroupData(module);
        Collection<DefinitionData> definitions = groupData == null ? null : groupData.getResolvedDefinitions();
        Set<LocatedReferable> result = new HashSet<>();
        if (definitions != null) {
          for (DefinitionData data : definitions) result.add(data.definition().getData());
        }
        return result;
      }).contains(ref));
    }

    private void check(Part part, ProgressReporter<List<? extends Concrete.ResolvableDefinition>> progressReporter) {
      for (CollectingOrderingListener.Element element : part.elements) {
        indicator.checkCanceled();
        int errorsBefore = part.errorReporter.getErrorList().size();
        progressReporter.beginItem(element.getAllDefinitions());
        element.feedTo(part.listener);
        progressReporter.endItem(element.getAllDefinitions(), getErrorsSince(part.errorReporter, errorsBefore));
      }
      commit(part);
      checked.addAndGet(part.elements.size());
    }

    private void commit(Part part) {
      jobs.withLock(() -> {
        // The results are kept even if the job is cancelled, unless the definitions themselves are outdated
        if (jobs.isInvalidatedSince(part.definitions, stamp)) throw new ComputationInterruptedException();

        // Drop the previously stored errors before storing the fresh ones, so that errors that are no longer produced
        // (e.g. an error that disappeared once the code was fixed, possibly after being broken and restored) do not linger.
        if (part.claim != null) {
          for (TCDefReferable definition : part.definitions) {
            ModuleLocation module = definition.getLocation();
            Map<LocatedReferable, List<GeneralError>> stale = module == null ? null : staleErrors.remove(module);
            if (stale != null) myServer.getErrorService().removeTypecheckingErrors(stale);
            myServer.getErrorService().resetDefinition(definition);
          }

          // A definition that picked nothing still has a recorded set, so that "used none" can be told apart from "never recorded"
          for (CollectingOrderingListener.Element element : part.elements) {
            for (Concrete.ResolvableDefinition definition : element.getAllDefinitions()) {
              part.usedInstances.putIfAbsent(definition.getData(), Collections.emptySet());
            }
          }
          for (Map.Entry<TCDefReferable, Set<TCDefReferable>> entry : part.usedInstances.entrySet()) {
            Definition typechecked = entry.getKey().getTypechecked();
            if (typechecked != null) typechecked.setUsedInstances(Set.copyOf(entry.getValue()));
          }
        }

        part.errorReporter.getErrorList().forEach(myServer.getErrorService()::store);
        part.dependencyCollector.copyTo(myServer.getDependencyCollector());
        if (part.claim != null) jobs.removeClaim(part.claim);
        part.committed = true;
        return null;
      });
      if (part.claim != null) part.claim.notifyFinished(true);
    }

    /** Must not be invoked while the part is being checked. */
    private void release(Part part) {
      jobs.withLock(() -> {
        if (part.released) return null;
        part.released = true;
        part.listener.computationInterrupted();
        if (part.claim != null) jobs.removeClaim(part.claim);
        return null;
      });
      if (part.claim != null) part.claim.notifyFinished(false);
    }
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

      // Definitions of Prelude are shared by all servers
      synchronized (Prelude.class) {
        if (!Prelude.isInitialized()) {
          GroupData prelude = myDependencies.get(Prelude.MODULE_LOCATION);
          new Prelude.PreludeTypechecking(concreteProvider).typecheckDefinitions(prelude.getResolvedDefinitions().stream().map(DefinitionData::definition).toList(), UnstoppableCancellationIndicator.INSTANCE);
          Prelude.initialize(prelude.getRawGroup());
        }
      }

      TypecheckingJobs jobs = myServer.getTypecheckingJobs();
      TypecheckingCancellationIndicator typecheckingIndicator = new TypecheckingCancellationIndicator(indicator);
      int[] checked = new int[1];
      boolean ok = new BooleanComputationRunner().run(typecheckingIndicator, () -> {
        TypecheckingJobs.Job job = jobs.startJob(typecheckingIndicator, numberOfThreads);
        Set<ModuleLocation> visitedModules = new HashSet<>();
        try {
          boolean again = true;
          for (boolean first = true; again; first = false) {
            Round round = new Round(concreteDefinitions, checkerFactory, concreteReferences, renamed, typecheckingIndicator, job, visitedModules);
            try {
              again = round.run(progressReporter, first, numberOfThreads);
            } finally {
              checked[0] += round.checked.get();
            }
          }
        } finally {
          jobs.finishJob(job);
        }
        return true;
      });

      myLogger.info(() -> "End typechecking definitions (" + checked[0] + ") " + (definitions == null ? "in " + myModules : definitions) + (ok ? "" : "; the computation is interrupted"));
      return checked[0];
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
