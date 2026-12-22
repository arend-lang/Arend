package org.arend.server.impl;

import org.arend.naming.reference.TCDefReferable;
import org.arend.typechecking.computation.ComputationRunner;
import org.arend.typechecking.computation.TypecheckingCancellationIndicator;
import org.arend.util.ComputationInterruptedException;
import org.arend.util.TaskGraph;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Coordinates typechecking jobs of a server that run simultaneously.
 *
 * <p>Every definition is typechecked by at most one job at a time: a job claims definitions before it checks them.
 * If a job needs a definition claimed by another one, it waits for the claim.
 * A job claims all of its definitions at once and waits only for the claims that already exist, so there are no deadlocks.
 * If a claim is released before the definition is checked, then the jobs that wait for it claim their definitions again.
 */
class TypecheckingJobs {
  /**
   * Definitions that are being typechecked together.
   */
  static class Claim {
    private final Set<TCDefReferable> myDefinitions;
    private final Runnable myPrioritize;
    private List<Consumer<Boolean>> myListeners = new ArrayList<>();
    private boolean myOK;

    /**
     * @param prioritize  asks the job that owns the claim to check these definitions before others.
     */
    Claim(Set<TCDefReferable> definitions, Runnable prioritize) {
      myDefinitions = definitions;
      myPrioritize = prioritize;
    }

    Set<TCDefReferable> getDefinitions() {
      return myDefinitions;
    }

    void prioritize() {
      myPrioritize.run();
    }

    /**
     * @param listener  receives true if the definitions were checked, and false if the claim was released.
     *                  It is invoked immediately if this has already happened.
     */
    void onFinished(Consumer<Boolean> listener) {
      synchronized (this) {
        if (myListeners != null) {
          myListeners.add(listener);
          return;
        }
      }
      listener.accept(myOK);
    }

    /** Must be invoked after the claim is removed. */
    void notifyFinished(boolean ok) {
      List<Consumer<Boolean>> listeners;
      synchronized (this) {
        listeners = myListeners;
        if (listeners == null) return;
        myListeners = null;
        myOK = ok;
      }
      for (Consumer<Boolean> listener : listeners) {
        listener.accept(ok);
      }
    }
  }

  class Job implements TaskGraph.Context {
    private final TypecheckingCancellationIndicator myIndicator;
    private final int myNumberOfThreads;
    private int myRunning; // guarded by myJobs
    private int myWaiting; // guarded by myJobs

    private Job(TypecheckingCancellationIndicator indicator, int numberOfThreads) {
      myIndicator = indicator;
      myNumberOfThreads = numberOfThreads;
    }

    @Override
    public void checkCanceled() {
      myIndicator.checkCanceled();
    }

    @Override
    public void runTask(@NotNull Runnable task) {
      // A job without threads runs in the thread of the caller, which may hold other locks, so it should not wait
      if (myNumberOfThreads > 1) startTask(this);
      try {
        ComputationRunner.withIndicator(myIndicator, () -> {
          task.run();
          return null;
        });
      } finally {
        if (myNumberOfThreads > 1) finishTask(this);
      }
    }
  }

  // Definitions are ordered under this lock, which may take a while, so the main one is not held at that time
  private final ReentrantLock myOrderingLock = new ReentrantLock();

  // Guards claims, invalidations, and commits of results. Should be held only for a short time.
  private final ReentrantLock myLock = new ReentrantLock();
  private final Map<TCDefReferable, Claim> myClaims = new ConcurrentHashMap<>(); // may be read without the lock
  private final Map<TCDefReferable, Long> myInvalidated = new WeakHashMap<>();
  private long myStamp;

  private final Set<Job> myJobs = new HashSet<>(); // guarded by its own monitor

  <T> T withLock(Supplier<T> supplier) {
    myLock.lock();
    try {
      return supplier.get();
    } finally {
      myLock.unlock();
    }
  }

  <T> T withOrderingLock(Supplier<T> supplier) {
    myOrderingLock.lock();
    try {
      return supplier.get();
    } finally {
      myOrderingLock.unlock();
    }
  }

  Job startJob(TypecheckingCancellationIndicator indicator, int numberOfThreads) {
    Job job = new Job(indicator, numberOfThreads);
    synchronized (myJobs) {
      myJobs.add(job);
    }
    return job;
  }

  void finishJob(Job job) {
    synchronized (myJobs) {
      myJobs.remove(job);
      myJobs.notifyAll();
    }
  }

  private List<Job> getJobs() {
    synchronized (myJobs) {
      return new ArrayList<>(myJobs);
    }
  }

  void cancelAll() {
    for (Job job : getJobs()) {
      job.myIndicator.cancel();
    }
  }

  /**
   * Waits until the number of running tasks of all jobs is less than the maximal number of threads of a job.
   * The job with the fewest running tasks goes first, so a small job does not wait for a large one.
   */
  private void startTask(Job job) {
    synchronized (myJobs) {
      job.myWaiting++;
      try {
        while (!canStart(job)) {
          job.checkCanceled();
          try {
            myJobs.wait(100);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ComputationInterruptedException();
          }
        }
        job.myRunning++;
      } finally {
        job.myWaiting--;
        // Another job may have been waiting for this one to go first
        if (myJobs.size() > 1) myJobs.notifyAll();
      }
    }
  }

  private boolean canStart(Job job) {
    int limit = 0;
    int running = 0;
    for (Job other : myJobs) {
      limit = Math.max(limit, other.myNumberOfThreads);
      running += other.myRunning;
      if (other.myWaiting > 0 && other.myRunning < job.myRunning) return false;
    }
    return running < limit;
  }

  private void finishTask(Job job) {
    synchronized (myJobs) {
      job.myRunning--;
      if (myJobs.size() > 1) myJobs.notifyAll();
    }
  }

  /** May be invoked without the lock. If it returns null, then the typechecked version of the definition is final. */
  Claim getClaim(TCDefReferable definition) {
    return myClaims.get(definition);
  }

  void addClaim(Claim claim) {
    assert myLock.isHeldByCurrentThread();
    for (TCDefReferable definition : claim.myDefinitions) {
      myClaims.put(definition, claim);
    }
  }

  void removeClaim(Claim claim) {
    assert myLock.isHeldByCurrentThread();
    for (TCDefReferable definition : claim.myDefinitions) {
      myClaims.remove(definition, claim);
    }
  }

  /** Changes whenever something is invalidated. */
  long getStamp() {
    return withLock(() -> myStamp);
  }

  boolean isInvalidatedSince(Collection<? extends TCDefReferable> definitions, long stamp) {
    assert myLock.isHeldByCurrentThread();
    if (myStamp == stamp) return false;
    for (TCDefReferable definition : definitions) {
      Long invalidated = myInvalidated.get(definition);
      if (invalidated != null && invalidated > stamp) return true;
    }
    return false;
  }

  /** Cancels the jobs that work on any of the definitions. */
  void invalidate(Set<? extends TCDefReferable> definitions) {
    assert myLock.isHeldByCurrentThread();
    myStamp++;
    for (TCDefReferable definition : definitions) {
      myInvalidated.put(definition, myStamp);
    }
    for (Job job : getJobs()) {
      job.myIndicator.cancel(definitions);
    }
  }
}
