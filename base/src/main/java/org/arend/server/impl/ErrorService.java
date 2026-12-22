package org.arend.server.impl;

import org.arend.ext.error.ErrorReporter;
import org.arend.ext.error.GeneralError;
import org.arend.ext.module.ModuleLocation;
import org.arend.naming.reference.LocatedReferable;

import java.util.*;
import java.util.function.Predicate;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class ErrorService implements ErrorReporter {
  private final Map<ModuleLocation, List<GeneralError>> myResolverErrors = new ConcurrentHashMap<>();
  private final Map<LocatedReferable, List<GeneralError>> myTypecheckingErrors = new ConcurrentHashMap<>();
  private final List<ErrorReporter> myErrorReporters = new CopyOnWriteArrayList<>();

  public void addErrorReporter(ErrorReporter errorReporter) {
    myErrorReporters.add(errorReporter);
  }

  public void setResolverErrors(ModuleLocation module, List<GeneralError> errors) {
    if (errors.isEmpty()) {
      myResolverErrors.remove(module);
    } else {
      myResolverErrors.put(module, errors);
      for (ErrorReporter errorReporter : myErrorReporters) {
        for (GeneralError error : errors) {
          errorReporter.report(error);
        }
      }
    }
  }

  public void clear() {
    myResolverErrors.clear();
    myTypecheckingErrors.clear();
  }

  public boolean hasErrors() {
    return !(myResolverErrors.isEmpty() && myTypecheckingErrors.isEmpty());
  }

  public Map<ModuleLocation, List<GeneralError>> getAllErrors() {
    Map<ModuleLocation, List<GeneralError>> result = new HashMap<>();
    for (Map.Entry<ModuleLocation, List<GeneralError>> entry : myResolverErrors.entrySet()) {
      result.put(entry.getKey(), new ArrayList<>(entry.getValue()));
    }
    for (Map.Entry<LocatedReferable, List<GeneralError>> entry : myTypecheckingErrors.entrySet()) {
      ModuleLocation module = entry.getKey().getLocation();
      if (module != null) {
        result.computeIfAbsent(module, k -> new ArrayList<>()).addAll(entry.getValue());
      }
    }
    return result;
  }

  public List<GeneralError> getTypecheckingErrors(LocatedReferable referable) {
    List<GeneralError> errors = myTypecheckingErrors.get(referable);
    return errors == null ? Collections.emptyList() : errors;
  }

  public List<GeneralError> getTypecheckingErrors(ModuleLocation module) {
    return getTypecheckingErrors(module, Collections.emptySet());
  }

  /** Like {@link #getTypecheckingErrors(ModuleLocation)}, but without the errors of the referables in {@code excluded}. */
  public List<GeneralError> getTypecheckingErrors(ModuleLocation module, Set<? extends LocatedReferable> excluded) {
    List<GeneralError> result = new ArrayList<>();
    for (Map.Entry<LocatedReferable, List<GeneralError>> entry : myTypecheckingErrors.entrySet()) {
      ModuleLocation errorModule = entry.getKey().getLocation();
      if (module.equals(errorModule) && !excluded.contains(entry.getKey())) {
        result.addAll(entry.getValue());
      }
    }
    return result;
  }

  public void resetDefinition(LocatedReferable referable) {
    myTypecheckingErrors.remove(referable);
  }

  /**
   * The name-resolution errors currently recorded for {@code module}, empty if there are none.
   *
   * <p>{@link #setResolverErrors} also pushes them to the registered reporters, but only when
   * the module is actually (re-)resolved. A process that outlives one pass over a library --
   * an IDE server, a daemon -- has to read them back from here to report them again.
   */
  public List<GeneralError> getResolverErrors(ModuleLocation module) {
    List<GeneralError> errors = myResolverErrors.get(module);
    return errors == null ? Collections.emptyList() : errors;
  }

  /** Forgets everything recorded for a module that is no longer part of the server. */
  public void removeModule(ModuleLocation module) {
    myResolverErrors.remove(module);
    clearTypecheckingErrors(module);
  }

  public void clearTypecheckingErrors(ModuleLocation module) {
    myTypecheckingErrors.keySet().removeIf(ref -> module.equals(ref.getLocation()));
  }

  /**
   * @return the current errors of the referables from {@code modules} that do not satisfy {@code excluded}.
   */
  Map<ModuleLocation, Map<LocatedReferable, List<GeneralError>>> getTypecheckingErrors(Set<ModuleLocation> modules, Predicate<LocatedReferable> excluded) {
    Map<ModuleLocation, Map<LocatedReferable, List<GeneralError>>> result = new HashMap<>();
    for (Map.Entry<LocatedReferable, List<GeneralError>> entry : myTypecheckingErrors.entrySet()) {
      ModuleLocation module = entry.getKey().getLocation();
      if (module != null && modules.contains(module) && !excluded.test(entry.getKey())) {
        result.computeIfAbsent(module, k -> new HashMap<>()).put(entry.getKey(), entry.getValue());
      }
    }
    return result;
  }

  /** Removes the specified errors unless something was reported for the same referable since they were obtained. */
  void removeTypecheckingErrors(Map<LocatedReferable, List<GeneralError>> errors) {
    for (Map.Entry<LocatedReferable, List<GeneralError>> entry : errors.entrySet()) {
      myTypecheckingErrors.computeIfPresent(entry.getKey(), (k, list) -> list == entry.getValue() ? null : list);
    }
  }

  @Override
  public void report(GeneralError error) {
    store(error);
    notifyReporters(error);
  }

  /** Stores the error without passing it to the registered reporters. */
  void store(GeneralError error) {
    error.forAffectedDefinitions((ref, newError) -> {
      if (ref instanceof LocatedReferable located) {
        // Lists are never modified, since they may be read by other threads
        myTypecheckingErrors.merge(located, List.of(newError), (list1, list2) -> {
          List<GeneralError> list = new ArrayList<>(list1.size() + list2.size());
          list.addAll(list1);
          list.addAll(list2);
          return Collections.unmodifiableList(list);
        });
      }
    });
  }

  void notifyReporters(GeneralError error) {
    for (ErrorReporter errorReporter : myErrorReporters) {
      errorReporter.report(error);
    }
  }
}