package org.arend.util;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Runs tasks that depend on each other in several threads.
 *
 * <p>A task starts only after all of its dependencies are finished, and it sees everything they wrote.
 * Among the tasks that can be started, the one that was added first is chosen.
 */
public class TaskGraph {
  // Terms may be deep, and the default size of the stack of a new thread is usually smaller than that of the main one
  private static final long STACK_SIZE = 64L * 1024 * 1024;

  private static class Task {
    final int index;
    final Runnable runnable;
    final List<Task> dependents = new ArrayList<>();
    int remaining;

    Task(int index, Runnable runnable) {
      this.index = index;
      this.runnable = runnable;
    }
  }

  private final List<Task> myTasks = new ArrayList<>();

  // The fields below are guarded by the monitor of this object while the tasks are running
  private final PriorityQueue<Task> myReady = new PriorityQueue<>(Comparator.comparingInt(task -> task.index));
  private int myUnfinished;
  private boolean myStopped;
  private int myFailedIndex;
  private Throwable myFailure;

  /**
   * @param dependencies  indices of tasks; they must be added before this one, so there are no cycles.
   * @return the index of the task.
   */
  public int addTask(@NotNull Iterable<Integer> dependencies, @NotNull Runnable runnable) {
    Task task = new Task(myTasks.size(), runnable);
    for (int dependency : dependencies) {
      if (dependency >= task.index) {
        throw new IllegalArgumentException("Task " + task.index + " depends on a later task " + dependency);
      }
      myTasks.get(dependency).dependents.add(task);
      task.remaining++;
    }
    myTasks.add(task);
    return task.index;
  }

  /**
   * Runs all tasks and waits for them.
   * If a task throws an exception, no other tasks are started, and it is rethrown after the ones that are already running stop.
   * If the current thread is interrupted, then so are the threads that run the tasks.
   */
  public void run(int numberOfThreads, @NotNull String threadName) {
    myUnfinished = myTasks.size();
    for (Task task : myTasks) {
      if (task.remaining == 0) myReady.add(task);
    }

    List<Thread> threads = new ArrayList<>();
    for (int i = 0; i < Math.min(numberOfThreads, myTasks.size()); i++) {
      Thread thread = new Thread(null, this::work, threadName + "-" + (i + 1), STACK_SIZE);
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
          synchronized (this) {
            stop();
          }
          threads.forEach(Thread::interrupt);
        }
      }
    }
    if (interrupted) Thread.currentThread().interrupt();

    // The threads are finished, so no synchronization is needed
    if (myFailure instanceof RuntimeException exception) throw exception;
    if (myFailure instanceof Error error) throw error;
    if (interrupted && myUnfinished > 0) throw new ComputationInterruptedException();
  }

  private void stop() {
    myStopped = true;
    notifyAll();
  }

  private synchronized Task take() {
    while (!myStopped && myUnfinished > 0) {
      Task task = myReady.poll();
      if (task != null) return task;
      try {
        wait();
      } catch (InterruptedException e) {
        // It is interrupted only by run, which has already stopped the tasks
        return null;
      }
    }
    return null;
  }

  private synchronized void finish(Task task) {
    myUnfinished--;
    for (Task dependent : task.dependents) {
      if (--dependent.remaining == 0) myReady.add(dependent);
    }
    notifyAll();
  }

  private synchronized void fail(Task task, Throwable throwable) {
    // An interruption is a consequence of a failure or a cancellation, so it does not hide other exceptions
    boolean interruption = throwable instanceof ComputationInterruptedException;
    boolean wasInterruption = myFailure instanceof ComputationInterruptedException;
    if (myFailure == null || wasInterruption && !interruption || wasInterruption == interruption && task.index < myFailedIndex) {
      myFailure = throwable;
      myFailedIndex = task.index;
    }
    stop();
  }

  private void work() {
    for (Task task = take(); task != null; task = take()) {
      try {
        task.runnable.run();
      } catch (Throwable e) {
        fail(task, e);
        return;
      }
      finish(task);
    }
  }
}
