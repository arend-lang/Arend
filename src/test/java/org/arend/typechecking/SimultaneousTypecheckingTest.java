package org.arend.typechecking;

import org.arend.core.definition.Definition;
import org.arend.error.DummyErrorReporter;
import org.arend.ext.error.ListErrorReporter;
import org.arend.ext.module.FullName;
import org.arend.ext.module.LongName;
import org.arend.ext.module.ModuleLocation;
import org.arend.ext.module.ModulePath;
import org.arend.naming.reference.TCDefReferable;
import org.arend.frontend.parser.ArendParser;
import org.arend.server.ProgressReporter;
import org.arend.term.concrete.Concrete;
import org.arend.term.group.ConcreteGroup;
import org.arend.typechecking.computation.BooleanCancellationIndicator;
import org.arend.typechecking.computation.CancellationIndicator;
import org.arend.typechecking.computation.UnstoppableCancellationIndicator;
import org.jetbrains.annotations.NotNull;
import org.junit.After;
import org.junit.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static org.junit.Assert.*;

/**
 * Several typechecking jobs of one server, as in the IDE.
 */
public class SimultaneousTypecheckingTest extends TypeCheckingTestCase {
  private final ExecutorService executor = Executors.newCachedThreadPool();
  private final Map<String, Integer> checked = new ConcurrentHashMap<>();
  private long modificationStamp = 1;

  @After
  public void shutdown() {
    executor.shutdownNow();
  }

  private static ModuleLocation location(String name) {
    return new ModuleLocation(MODULE.getLibraryName(), MODULE.getLocationKind(), new ModulePath(name));
  }

  private void update(String name, String text) {
    ModuleLocation module = location(name);
    ListErrorReporter errors = new ListErrorReporter();
    ConcreteGroup group = ArendParser.parseModule(text, module, errors);
    assertEquals(List.of(), errors.getErrorList());
    server.updateModule(modificationStamp++, module, () -> group);
  }

  private void resolve(String... names) {
    server.getCheckerFor(Arrays.stream(names).map(SimultaneousTypecheckingTest::location).toList()).resolveAll(UnstoppableCancellationIndicator.INSTANCE, ProgressReporter.empty());
  }

  private Definition get(String module, String name) {
    return Objects.requireNonNull(server.getResolvedDefinitions(location(module)).stream()
      .map(data -> data.definition().getData())
      .filter((TCDefReferable ref) -> ref.getRefName().equals(name)).findFirst().orElseThrow().getTypechecked(), name);
  }

  /** Counts how many times every definition is checked and invokes the action before it. */
  private Future<Integer> start(int threads, CancellationIndicator indicator, String definition, Consumer<String> action, String... modules) {
    List<ModuleLocation> locations = Arrays.stream(modules).map(SimultaneousTypecheckingTest::location).toList();
    List<FullName> definitions = definition == null ? null : List.of(new FullName(locations.getFirst(), new LongName(definition)));
    return executor.submit(() -> server.getCheckerFor(locations).typecheck(definitions, DummyErrorReporter.INSTANCE, indicator, new ProgressReporter<>() {
      @Override
      public void beginProcessing(int numberOfItems) {}

      @Override
      public void beginItem(@NotNull List<? extends Concrete.ResolvableDefinition> item) {
        for (Concrete.ResolvableDefinition def : item) {
          action.accept(def.getData().getRefName());
        }
      }

      @Override
      public void endItem(@NotNull List<? extends Concrete.ResolvableDefinition> item) {
        for (Concrete.ResolvableDefinition def : item) {
          checked.merge(def.getData().getRefName(), 1, Integer::sum);
        }
      }
    }, threads));
  }

  private Future<Integer> start(int threads, Consumer<String> action, String... modules) {
    return start(threads, UnstoppableCancellationIndicator.INSTANCE, null, action, modules);
  }

  private static void await(CountDownLatch latch) {
    try {
      assertTrue(latch.await(20, TimeUnit.SECONDS));
    } catch (InterruptedException e) {
      throw new RuntimeException(e);
    }
  }

  /** Reaches the first latch and waits for the second one when the definition is about to be checked. */
  private static Consumer<String> blockAt(String name, CountDownLatch reached, CountDownLatch resume) {
    return def -> {
      if (def.equals(name)) {
        reached.countDown();
        await(resume);
      }
    };
  }

  private static int get(Future<Integer> future) throws Exception {
    return future.get(20, TimeUnit.SECONDS);
  }

  private void assertNoErrors() {
    assertTrue(server.getErrorMap().toString(), server.getErrorMap().isEmpty());
  }

  private void independentJobs(int threads) throws Exception {
    update("A", "\\func a => 0");
    update("B", "\\func b => 1");
    CountDownLatch reached = new CountDownLatch(1);
    CountDownLatch resume = new CountDownLatch(1);
    Future<Integer> first = start(threads, blockAt("a", reached, resume), "A");
    await(reached);
    assertEquals(1, get(start(threads, def -> {}, "B")));
    assertFalse(first.isDone());
    resume.countDown();
    assertEquals(1, get(first));
    assertNoErrors();
  }

  @Test
  public void independentJobsInCurrentThreads() throws Exception {
    independentJobs(1);
  }

  @Test
  public void independentJobsInParallel() throws Exception {
    independentJobs(4);
  }

  @Test
  public void overlappingJobsCheckDefinitionsOnce() throws Exception {
    StringBuilder builder = new StringBuilder("\\func c0 => 0\n");
    for (int i = 1; i < 200; i++) builder.append("\\func c").append(i).append(" : c0 = 0 => ").append(i < 5 ? "idp" : "c" + (i - 4)).append('\n');
    for (int run = 0; run < 10; run++) {
      checked.clear();
      update("C", builder + "\\func run" + run + " => c199\n\\func bad" + run + " : c0 = 1 => {?}\n");
      update("A", "\\import C\n\\func a" + run + " => c199");
      update("B", "\\import C\n\\func b" + run + " => c198");
      resolve("A", "B", "C");
      List<Future<Integer>> futures = List.of(start(4, def -> {}, "A"), start(4, def -> {}, "B"), start(1, def -> {}, "C"), start(4, def -> {}, "A", "B", "C"));
      for (Future<Integer> future : futures) get(future);
      for (Map.Entry<String, Integer> entry : checked.entrySet()) assertEquals(entry.getKey(), 1, (int) entry.getValue());
      assertEquals(Definition.TypeCheckingStatus.NO_ERRORS, get("A", "a" + run).status());
      assertEquals(Definition.TypeCheckingStatus.NO_ERRORS, get("B", "b" + run).status());
      // The error is neither lost nor duplicated
      assertEquals(Set.of(location("C")), server.getErrorMap().keySet());
      assertEquals(1, server.getErrorMap().get(location("C")).size());
    }
  }

  @Test
  public void waitingJobIsServedFirst() throws Exception {
    StringBuilder builder = new StringBuilder("\\func first => 0\n");
    for (int i = 0; i < 100; i++) builder.append("\\func f").append(i).append(" => 0\n");
    update("A", builder.append("\\func dep => 0\n\\func last => dep\n").toString());
    CountDownLatch reached = new CountDownLatch(1);
    CountDownLatch resume = new CountDownLatch(1);
    List<String> order = Collections.synchronizedList(new ArrayList<>());
    Consumer<String> block = blockAt("first", reached, resume);
    Future<Integer> first = start(1, def -> { order.add(def); block.accept(def); }, "A");
    await(reached);
    Future<Integer> second = start(1, UnstoppableCancellationIndicator.INSTANCE, "last", def -> fail(def), "A");
    Thread.sleep(500);
    assertFalse(second.isDone());
    resume.countDown();
    assertTrue(get(second) > 0);
    assertEquals(103, get(first));
    assertEquals(List.of("first", "dep", "last"), order.subList(0, 3));
  }

  private void cancelledJob(int threads) throws Exception {
    update("C", "\\func c => 0\n\\func d => c\n\\func e => d");
    update("A", "\\import C\n\\func a : e = 0 => idp");
    resolve("A");
    CountDownLatch reached = new CountDownLatch(1);
    CountDownLatch resume = new CountDownLatch(1);
    CancellationIndicator indicator = new BooleanCancellationIndicator();
    Future<Integer> first = start(threads, indicator, null, blockAt("d", reached, resume), "C");
    await(reached);
    Future<Integer> second = start(threads, def -> {}, "A");
    Thread.sleep(300);
    assertFalse(second.isDone());
    indicator.cancel();
    resume.countDown();
    get(first);
    assertTrue(get(second) > 0);
    assertEquals(Definition.TypeCheckingStatus.NO_ERRORS, get("A", "a").status());
    assertEquals(1, (int) checked.get("c"));
    assertNoErrors();
    typecheckNothing("A", "C");
  }

  private void typecheckNothing(String... modules) throws Exception {
    assertEquals(0, get(start(1, def -> fail(def), modules)));
  }

  @Test
  public void anotherJobContinuesAfterCancellation() throws Exception {
    cancelledJob(1);
  }

  @Test
  public void anotherJobContinuesAfterCancellationInParallel() throws Exception {
    cancelledJob(4);
  }

  @Test
  public void waitingJobCanBeCancelled() throws Exception {
    update("A", "\\func a => 0");
    CountDownLatch reached = new CountDownLatch(1);
    CountDownLatch resume = new CountDownLatch(1);
    Future<Integer> first = start(4, blockAt("a", reached, resume), "A");
    await(reached);
    CancellationIndicator indicator = new BooleanCancellationIndicator();
    Future<Integer> second = start(4, indicator, null, def -> fail(def), "A");
    indicator.cancel();
    assertEquals(0, get(second));
    resume.countDown();
    assertEquals(1, get(first));
  }

  @Test
  public void editCancelsOnlyAffectedJobs() throws Exception {
    update("A", "\\func a => 0\n\\func a' => a");
    update("B", "\\func b => 0\n\\func b' => b");
    resolve("A", "B");
    CountDownLatch reached = new CountDownLatch(2);
    CountDownLatch resume = new CountDownLatch(1);
    Future<Integer> first = start(4, blockAt("a'", reached, resume), "A");
    Future<Integer> second = start(4, blockAt("b'", reached, resume), "B");
    await(reached);
    update("A", "\\func a => 1\n\\func a' => a");
    resolve("A");
    resume.countDown();
    get(first);
    assertEquals(2, get(second));
    assertEquals(Definition.TypeCheckingStatus.NO_ERRORS, get("B", "b'").status());

    // Nothing that is based on the old version is left
    assertEquals(2, get(start(4, def -> {}, "A")));
    update("D", "\\import A\n\\func d : a' = 1 => idp");
    assertEquals(1, get(start(4, def -> {}, "D")));
    assertNoErrors();
  }

  @Test
  public void allJobsAreCancelled() throws Exception {
    update("A", "\\func a => 0\n\\func a' => a");
    update("B", "\\func b => 0\n\\func b' => b");
    CountDownLatch reached = new CountDownLatch(2);
    CountDownLatch resume = new CountDownLatch(1);
    Future<Integer> first = start(1, new BooleanCancellationIndicator(), null, blockAt("a", reached, resume), "A");
    Future<Integer> second = start(4, new BooleanCancellationIndicator(), null, blockAt("b", reached, resume), "B");
    await(reached);
    server.cancelTypechecking();
    resume.countDown();
    get(first);
    get(second);
    assertFalse(checked.containsKey("a'"));
    assertFalse(checked.containsKey("b'"));
  }
}
