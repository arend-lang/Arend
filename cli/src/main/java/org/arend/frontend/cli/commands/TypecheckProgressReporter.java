package org.arend.frontend.cli.commands;

import org.arend.ext.error.GeneralError;
import org.arend.ext.module.ModuleLocation;
import org.arend.frontend.cli.CommandContext;
import org.arend.frontend.cli.daemon.server.StreamRedirector;
import org.arend.naming.reference.LocatedReferable;
import org.arend.naming.reference.TCDefReferable;
import org.arend.server.ProgressReporter;
import org.arend.term.concrete.Concrete;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Shows the progress of typechecking several modules in several threads, and prints errors as soon as they are found.
 *
 * <p>The progress line counts finished modules and names the one that was finished last, so the number and the name change together.
 * A module that is still being checked would be misleading: the number grows because of the other threads.
 * If nothing happens for a while, the line names the definition that has been running the longest,
 * so that a slow definition can be told from a hang. It says "Typechecking" only about something that is running.
 *
 * <p>Must be created by the thread that runs the command: its output streams are the ones that are used.
 */
class TypecheckProgressReporter implements ProgressReporter<List<? extends Concrete.ResolvableDefinition>>, AutoCloseable {
  private static final long SLOW_DEFINITION_MILLIS = 3000;

  private record Running(TCDefReferable definition, long startTime) {}

  private final CommandContext myContext;
  private final Set<ModuleLocation> myModules;
  private final ProgressReporter<List<? extends Concrete.ResolvableDefinition>> myReporter;
  private final Consumer<Runnable> myOutput = StreamRedirector.bindCurrentThread();
  private final ScheduledExecutorService myTimer = Executors.newSingleThreadScheduledExecutor(runnable -> {
    Thread thread = new Thread(runnable, "arend-progress");
    thread.setDaemon(true);
    return thread;
  });

  // Everything below, as well as the output, is guarded by the monitor of this object
  private final Map<ModuleLocation, Integer> myRemaining = new HashMap<>();
  private final Map<Thread, Running> myRunning = new LinkedHashMap<>(); // Every thread checks one item at a time; the oldest one is the first
  private final Set<LocatedReferable> myReported = new HashSet<>();
  private int myTotal;
  private int myFinished;
  private ModuleLocation myLastFinished;
  private int myErrors;
  private int myGoals;
  private boolean myOutdated = true;
  private long myLastTime;
  private TCDefReferable mySlowDefinition;
  private boolean myClosed;

  /**
   * @param modules   only these modules are counted, and errors are printed only for them.
   * @param reporter  also receives all the events; it must be thread-safe.
   */
  TypecheckProgressReporter(CommandContext context, Set<ModuleLocation> modules, ProgressReporter<List<? extends Concrete.ResolvableDefinition>> reporter) {
    myContext = context;
    myModules = modules;
    myReporter = reporter;
    myTimer.scheduleWithFixedDelay(this::showSlowDefinition, 1, 1, TimeUnit.SECONDS);
  }

  /** Only the modules from {@link #myModules}: definitions of others, such as generated ones, may also be checked. */
  private Set<ModuleLocation> getModules(List<? extends Concrete.ResolvableDefinition> item) {
    Set<ModuleLocation> result = new HashSet<>();
    for (Concrete.ResolvableDefinition definition : item) {
      ModuleLocation module = definition.getData().getLocation();
      if (module != null && myModules.contains(module)) result.add(module);
    }
    return result;
  }

  @Override
  public void beginProcessing(int numberOfItems) {
    myReporter.beginProcessing(numberOfItems);
  }

  @Override
  public synchronized void beginProcessing(@NotNull List<? extends List<? extends Concrete.ResolvableDefinition>> items) {
    for (List<? extends Concrete.ResolvableDefinition> item : items) {
      for (ModuleLocation module : getModules(item)) {
        myRemaining.merge(module, 1, Integer::sum);
      }
    }
    myTotal = myRemaining.size();
    myReporter.beginProcessing(items);
  }

  @Override
  public void beginItem(@NotNull List<? extends Concrete.ResolvableDefinition> item) {
    synchronized (this) {
      myRunning.put(Thread.currentThread(), new Running(item.getFirst().getData(), System.currentTimeMillis()));
      if (myOutdated) show(null);
    }
    myReporter.beginItem(item);
  }

  @Override
  public void endItem(@NotNull List<? extends Concrete.ResolvableDefinition> item) {
    endItem(item, List.of());
  }

  @Override
  public void endItem(@NotNull List<? extends Concrete.ResolvableDefinition> item, @NotNull List<GeneralError> errors) {
    myReporter.endItem(item, errors);
    synchronized (this) {
      Running running = myRunning.remove(Thread.currentThread());
      if (running != null && running.definition == mySlowDefinition) myOutdated = true;
      for (ModuleLocation module : getModules(item)) {
        if (myRemaining.merge(module, -1, Integer::sum) == 0) {
          myFinished++;
          myLastFinished = module;
          myOutdated = true;
        }
      }
      for (GeneralError error : errors) {
        // The error store splits errors in the same way
        error.forAffectedDefinitions((ref, affected) -> {
          if (ref instanceof LocatedReferable located && myModules.contains(located.getLocation())) {
            print(located, affected);
          }
        });
      }
      if (myOutdated) show(null);
    }
  }

  private void print(LocatedReferable referable, GeneralError error) {
    myReported.add(referable);
    if (error.level == GeneralError.Level.ERROR) myErrors++;
    if (error.level == GeneralError.Level.GOAL) myGoals++;
    myOutput.accept(() -> myContext.reportAndPrint(referable.getLocation(), error));
    myOutdated = true;
  }

  private void show(TCDefReferable slowDefinition) {
    if (myTotal == 0) return;
    String text;
    if (slowDefinition != null) {
      text = "Typechecking " + slowDefinition.getRefFullName();
    } else if (myLastFinished != null) {
      text = myLastFinished.getModulePath().toString();
    } else if (!myRunning.isEmpty()) {
      TCDefReferable definition = myRunning.values().iterator().next().definition;
      ModuleLocation module = definition.getLocation();
      text = "Typechecking " + (module == null ? definition.getRefFullName() : module.getModulePath());
    } else {
      return;
    }
    myOutput.accept(() -> myContext.reportProgress(myFinished, myTotal, getSummary() + text));
    mySlowDefinition = slowDefinition;
    myOutdated = false;
    myLastTime = System.currentTimeMillis();
  }

  /** It precedes the name, since it changes rarely and would jump around after a text of variable length. */
  private String getSummary() {
    if (myErrors == 0 && myGoals == 0) return "";
    String errors = myErrors == 0 ? "" : myErrors + (myErrors == 1 ? " error" : " errors");
    String goals = myGoals == 0 ? "" : myGoals + (myGoals == 1 ? " goal" : " goals");
    return "(" + errors + (errors.isEmpty() || goals.isEmpty() ? "" : ", ") + goals + ") ";
  }

  private synchronized void showSlowDefinition() {
    if (myClosed || myRunning.isEmpty()) return;
    long time = System.currentTimeMillis();
    Running oldest = myRunning.values().iterator().next();
    if (oldest.definition != mySlowDefinition && time - oldest.startTime >= SLOW_DEFINITION_MILLIS && time - myLastTime >= SLOW_DEFINITION_MILLIS) {
      show(oldest.definition);
    }
  }

  /** The definitions whose errors are already printed. */
  synchronized @NotNull Set<LocatedReferable> getReportedDefinitions() {
    return new HashSet<>(myReported);
  }

  /** Nothing is printed after this. */
  @Override
  public void close() {
    synchronized (this) {
      myClosed = true;
    }
    myTimer.shutdownNow();
  }
}
