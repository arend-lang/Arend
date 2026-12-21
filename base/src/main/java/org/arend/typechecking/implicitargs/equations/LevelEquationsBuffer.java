package org.arend.typechecking.implicitargs.equations;

import org.arend.core.context.binding.LevelVariable;
import org.arend.core.context.binding.inference.InferenceLevelVariable;
import org.arend.core.sort.Level;
import org.arend.ext.core.ops.CMP;
import org.arend.term.concrete.Concrete;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Equations that do not solve anything, but record simple level equations so that they can be added to the actual equations later.
 * It is used by speculative comparisons: the recorded equations are added only if the comparison succeeds.
 * Only equations {@code l1 + c ? l2 + c} (with the same max constant on both sides), where at least one of the variables is an inference variable, are recorded;
 * such equations never cause errors when added to {@link TwoStageEquations}.
 */
public class LevelEquationsBuffer extends DummyEquations {
  private record Entry(Level level1, Level level2, CMP cmp, Concrete.SourceNode sourceNode) {}

  private final List<Entry> myEntries = new ArrayList<>();

  @Override
  public boolean addEquation(Level level1, Level level2, CMP cmp, Concrete.SourceNode sourceNode) {
    if (level1.isInfinity() || level2.isInfinity() || level1.getVarPairs().size() != 1 || level2.getVarPairs().size() != 1 || !level1.getConstant().equals(level2.getConstant())) {
      return false;
    }
    Map.Entry<LevelVariable, BigInteger> entry1 = level1.getVarPairs().iterator().next();
    Map.Entry<LevelVariable, BigInteger> entry2 = level2.getVarPairs().iterator().next();
    if (!entry1.getValue().equals(entry2.getValue()) || !(entry1.getKey() instanceof InferenceLevelVariable || entry2.getKey() instanceof InferenceLevelVariable)) {
      return false;
    }
    myEntries.add(new Entry(level1, level2, cmp, sourceNode));
    return true;
  }

  /**
   * @return the number of recorded equations; it can be passed to {@link #rollback} to discard the equations recorded after this call.
   */
  public int mark() {
    return myEntries.size();
  }

  public void rollback(int mark) {
    myEntries.subList(mark, myEntries.size()).clear();
  }

  /**
   * Adds the recorded equations to {@code equations}.
   */
  public boolean commit(Equations equations) {
    for (Entry entry : myEntries) {
      if (!equations.addEquation(entry.level1, entry.level2, entry.cmp, entry.sourceNode)) {
        return false;
      }
    }
    return true;
  }
}
