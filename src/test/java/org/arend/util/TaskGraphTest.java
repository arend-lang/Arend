package org.arend.util;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class TaskGraphTest {
  @Test
  public void tasksWaitForDependencies() {
    int n = 5000;
    Random random = new Random(1);
    boolean[] done = new boolean[n]; // not volatile: the graph must make writes of dependencies visible
    AtomicInteger errors = new AtomicInteger();
    TaskGraph graph = new TaskGraph();
    for (int i = 0; i < n; i++) {
      List<Integer> dependencies = new ArrayList<>();
      for (int j = 0; i > 0 && j < 3; j++) {
        dependencies.add(random.nextInt(i)); // may contain duplicates
      }
      int index = i;
      assertEquals(i, graph.addTask(dependencies, () -> {
        for (int dependency : dependencies) {
          if (!done[dependency]) errors.incrementAndGet();
        }
        done[index] = true;
      }));
    }
    graph.run(8, "test");
    assertEquals(0, errors.get());
    for (boolean value : done) assertTrue(value);
  }

  @Test
  public void independentTasksRunSimultaneously() {
    TaskGraph graph = new TaskGraph();
    CountDownLatch latch = new CountDownLatch(2);
    AtomicBoolean ok = new AtomicBoolean(true);
    for (int i = 0; i < 2; i++) {
      graph.addTask(Collections.emptyList(), () -> {
        latch.countDown();
        try {
          if (!latch.await(10, TimeUnit.SECONDS)) ok.set(false);
        } catch (InterruptedException e) {
          ok.set(false);
        }
      });
    }
    graph.run(2, "test");
    assertTrue(ok.get());
  }

  @Test
  public void failureStopsOtherTasks() {
    TaskGraph graph = new TaskGraph();
    AtomicBoolean started = new AtomicBoolean();
    int first = graph.addTask(Collections.emptyList(), () -> { throw new IllegalStateException("first"); });
    graph.addTask(List.of(first), () -> started.set(true));
    IllegalStateException exception = assertThrows(IllegalStateException.class, () -> graph.run(4, "test"));
    assertEquals("first", exception.getMessage());
    assertFalse(started.get());
  }

  @Test(timeout = 20000)
  public void interruptionStopsTasks() {
    TaskGraph graph = new TaskGraph();
    Thread main = Thread.currentThread();
    int first = graph.addTask(Collections.emptyList(), () -> {
      main.interrupt();
      while (!Thread.currentThread().isInterrupted()) Thread.onSpinWait();
      throw new ComputationInterruptedException();
    });
    graph.addTask(List.of(first), () -> fail());
    assertThrows(ComputationInterruptedException.class, () -> graph.run(2, "test"));
    assertTrue(Thread.interrupted());
  }

  @Test
  public void emptyGraph() {
    new TaskGraph().run(4, "test");
  }

  @Test
  public void laterDependencyIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> new TaskGraph().addTask(List.of(0), () -> {}));
  }
}
