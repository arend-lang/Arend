package org.arend.frontend;

import org.arend.ext.util.Pair;
import org.arend.naming.reference.TCDefReferable;
import org.arend.server.ProgressReporter;
import org.arend.term.concrete.Concrete;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class TimedProgressReporter implements ProgressReporter<List<? extends Concrete.ResolvableDefinition>> {
  // The double-checker reports from several threads
  private final Map<TCDefReferable, Pair<Long,Long>> myTimes = new ConcurrentHashMap<>();

  public static @NotNull String timeToString(long time) {
    if (time < 10000) {
      return time + "ms";
    }
    if (time < 60000) {
      return time / 1000 + ("." + (time / 100 % 10)) + "s";
    }

    long seconds = time / 1000;
    return (seconds / 60) + "m" + (seconds % 60) + "s";
  }

  @Override
  public void beginProcessing(int numberOfItems) {}

  @Override
  public void beginItem(@NotNull List<? extends Concrete.ResolvableDefinition> item) {
    for (Concrete.ResolvableDefinition definition : item) {
      begin(definition.getData());
    }
  }

  @Override
  public void endItem(@NotNull List<? extends Concrete.ResolvableDefinition> item) {
    for (Concrete.ResolvableDefinition definition : item) {
      end(definition.getData());
    }
  }

  /** A view of this reporter for the double-checker, which has only references to definitions. */
  public @NotNull ProgressReporter<TCDefReferable> forReferables() {
    return new ProgressReporter<>() {
      @Override
      public void beginProcessing(int numberOfItems) {}

      @Override
      public void beginItem(@NotNull TCDefReferable item) {
        begin(item);
      }

      @Override
      public void endItem(@NotNull TCDefReferable item) {
        end(item);
      }
    };
  }

  private void begin(TCDefReferable definition) {
    myTimes.compute(definition, (r,pair) -> new Pair<>(System.currentTimeMillis(), pair == null ? 0 : pair.proj2));
  }

  private void end(TCDefReferable definition) {
    myTimes.compute(definition, (r,pair) -> pair == null ? new Pair<>(0L, 0L) : new Pair<>(pair.proj1, pair.proj2 + (System.currentTimeMillis() - pair.proj1)));
  }

  /** Prints the times collected since the previous call, and forgets them. */
  public void print() {
    print(false);
  }

  /**
   * Prints the times collected since the previous call, and forgets them.
   *
   * @param qualify whether to prefix each name with its module, for lists that span several modules.
   */
  public void print(boolean qualify) {
    if (myTimes.isEmpty()) return;

    System.out.println();
    List<Pair<TCDefReferable,Long>> list = new ArrayList<>(myTimes.size());
    for (Map.Entry<TCDefReferable, Pair<Long, Long>> entry : myTimes.entrySet()) {
      list.add(new Pair<>(entry.getKey(), entry.getValue().proj2));
    }
    list.sort((o1, o2) -> Long.compare(o2.proj2, o1.proj2));
    for (Pair<TCDefReferable, Long> pair : list) {
      System.out.println((qualify ? pair.proj1.getRefFullName() : pair.proj1.getRefLongName()) + ": " + timeToString(pair.proj2));
    }
    myTimes.clear();
  }
}
