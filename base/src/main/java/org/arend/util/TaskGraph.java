package org.arend.util;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Runs tasks that depend on each other in several threads.
 *
 * <p>A task starts only after all of its dependencies are finished, and it sees everything they wrote.
 * Among the tasks that can be started, the one that was added first is chosen, but see {@link #prioritize}.
 *
 * <p>Tasks may also depend on something that happens outside the graph, see {@link #addExternalDependency}.
 */
public class TaskGraph {
  // Terms may be deep, and the default size of the stack of a new thread is usually smaller than that of the main one
  private static final long STACK_SIZE = 64L * 1024 * 1024;

  // How often threads that have nothing to do check whether the computation is cancelled
  private static final long CHECK_MILLIS = 100;

  /** Invoked in the threads that run the tasks; it can be used to limit their number and to set their context. */
  public interface Context {
    Context EMPTY = new Context() {};

    /** @throws ComputationInterruptedException if the tasks should be stopped. */
    default void checkCanceled() {}

    default void runTask(@NotNull Runnable task) {
      task.run();
    }
  }

  private static class Task {
    final int index;
    final Runnable runnable;
    final Runnable onSkip;
    final List<Task> dependencies = new ArrayList<>();
    final List<Task> dependents = new ArrayList<>();
    int remaining;
    boolean urgent;
    boolean done;

    Task(int index, Runnable runnable, Runnable onSkip) {
      this.index = index;
      this.runnable = runnable;
      this.onSkip = onSkip;
    }
  }

  // All the fields are guarded by the monitor of this object. Callbacks are never invoked under it.
  private final List<Task> myTasks = new ArrayList<>();
  private final PriorityQueue<Task> myReady = new PriorityQueue<>(Comparator.<Task>comparingInt(task -> task.urgent ? 0 : 1).thenComparingInt(task -> task.index));
  private int myUnfinished;
  private boolean myStopped;
  private int myFailedIndex;
  private Throwable myFailure;

  /**
   * @param dependencies  indices of tasks; they must be added before this one, so there are no cycles.
   * @return the index of the task.
   */
  public int addTask(@NotNull Iterable<Integer> dependencies, @NotNull Runnable runnable) {
    return addTask(dependencies, runnable, () -> {});
  }

  /**
   * @param onSkip  invoked if the task will not be run because one of its external dependencies failed.
   */
  public synchronized int addTask(@NotNull Iterable<Integer> dependencies, @NotNull Runnable runnable, @NotNull Runnable onSkip) {
    Task task = new Task(myTasks.size(), runnable, onSkip);
    for (int dependency : dependencies) {
      if (dependency >= task.index) {
        throw new IllegalArgumentException("Task " + task.index + " depends on a later task " + dependency);
      }
      Task dependencyTask = myTasks.get(dependency);
      dependencyTask.dependents.add(task);
      task.dependencies.add(dependencyTask);
      task.remaining++;
    }
    myTasks.add(task);
    myUnfinished++;
    return task.index;
  }

  /**
   * Makes the task wait until {@link #finishExternalDependency} is invoked. Must be invoked before the tasks are run.
   */
  public synchronized void addExternalDependency(int index) {
    myTasks.get(index).remaining++;
  }

  /**
   * All tasks must be added before the first call.
   *
   * @param ok  if it is false, then the task and everything that depends on it are skipped.
   */
  public void finishExternalDependency(int index, boolean ok) {
    List<Runnable> callbacks = new ArrayList<>();
    synchronized (this) {
      Task task = myTasks.get(index);
      if (ok) {
        dependencyFinished(task);
      } else {
        Deque<Task> toSkip = new ArrayDeque<>();
        toSkip.add(task);
        while (!toSkip.isEmpty()) {
          Task skipped = toSkip.pop();
          if (skipped.done) continue;
          skipped.done = true;
          myUnfinished--;
          callbacks.add(skipped.onSkip);
          toSkip.addAll(skipped.dependents);
        }
      }
      notifyAll();
    }
    callbacks.forEach(Runnable::run);
  }

  /**
   * Runs the task and everything it depends on before other tasks.
   */
  public synchronized void prioritize(int index) {
    Deque<Task> toVisit = new ArrayDeque<>();
    toVisit.add(myTasks.get(index));
    while (!toVisit.isEmpty()) {
      Task task = toVisit.pop();
      if (task.done || task.urgent) continue;
      boolean ready = myReady.remove(task);
      task.urgent = true;
      if (ready) myReady.add(task);
      toVisit.addAll(task.dependencies);
    }
  }

  public void run(int numberOfThreads, @NotNull String threadName) {
    run(numberOfThreads, threadName, Context.EMPTY);
  }

  /**
   * Runs all tasks and waits for them.
   * If a task throws an exception, no other tasks are started, and it is rethrown after the ones that are already running stop.
   * If the current thread is interrupted, then so are the threads that run the tasks.
   */
  public void run(int numberOfThreads, @NotNull String threadName, @NotNull Context context) {
    int numberOfTasks = start();
    List<Thread> threads = new ArrayList<>();
    for (int i = 0; i < Math.min(numberOfThreads, numberOfTasks); i++) {
      Thread thread = new Thread(null, () -> work(context), threadName + "-" + (i + 1), STACK_SIZE);
      thread.setDaemon(true);
      threads.add(thread);
    }
    threads.forEach(Thread::start);

    boolean interrupted = false;
    for (Thread thread : threads) {
      while (true) {
        try {
          thread.join();
          break;
        } catch (InterruptedException e) {
          interrupted = true;
          stop();
          threads.forEach(Thread::interrupt);
        }
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
    finish(interrupted);
  }

  /**
   * The same as {@link #run}, but does not create threads.
   */
  public void runInCurrentThread(@NotNull Context context) {
    start();
    work(context);
    finish(Thread.currentThread().isInterrupted());
  }

  private synchronized int start() {
    myReady.clear();
    for (Task task : myTasks) {
      if (task.remaining == 0 && !task.done) myReady.add(task);
    }
    return myUnfinished;
  }

  private synchronized void finish(boolean interrupted) {
    if (myFailure instanceof RuntimeException exception) throw exception;
    if (myFailure instanceof Error error) throw error;
    if (interrupted && myUnfinished > 0) throw new ComputationInterruptedException();
  }

  private synchronized void stop() {
    myStopped = true;
    notifyAll();
  }

  private void dependencyFinished(Task task) {
    if (--task.remaining == 0 && !task.done) myReady.add(task);
  }

  private Task take(Context context) {
    while (true) {
      synchronized (this) {
        if (myStopped || myUnfinished == 0) return null;
        Task task = myReady.poll();
        if (task != null) return task;
        try {
          wait(CHECK_MILLIS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          myStopped = true;
          notifyAll();
          return null;
        }
      }
      context.checkCanceled();
    }
  }

  private synchronized void finish(Task task) {
    task.done = true;
    myUnfinished--;
    for (Task dependent : task.dependents) {
      dependencyFinished(dependent);
    }
    notifyAll();
  }

  private synchronized void fail(int index, Throwable throwable) {
    // An interruption is a consequence of a failure or a cancellation, so it does not hide other exceptions
    boolean interruption = throwable instanceof ComputationInterruptedException;
    boolean wasInterruption = myFailure instanceof ComputationInterruptedException;
    if (myFailure == null || wasInterruption && !interruption || wasInterruption == interruption && index < myFailedIndex) {
      myFailure = throwable;
      myFailedIndex = index;
    }
    stop();
  }

  private void work(Context context) {
    Task task = null;
    try {
      while ((task = take(context)) != null) {
        context.runTask(task.runnable);
        finish(task);
      }
    } catch (Throwable e) {
      fail(task == null ? Integer.MAX_VALUE : task.index, e);
    }
  }
}
