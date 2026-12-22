package org.arend.core.expr;

import org.arend.core.definition.CallableDefinition;
import org.arend.core.subst.Levels;
import org.arend.ext.core.level.LevelSubstitution;
import org.jetbrains.annotations.NotNull;

public abstract class LeveledDefCallExpression extends DefCallExpression implements BaseDefCallExpression {
  private Levels myLevels;

  public LeveledDefCallExpression(CallableDefinition definition, Levels levels) {
    super(definition);
    myLevels = levels;
  }

  @Override
  @NotNull
  public Levels getLevels() {
    return myLevels;
  }

  public void setLevels(Levels levels) {
    myLevels = levels;
  }

  @Override
  public @NotNull LevelSubstitution getLevelSubstitution() {
    return myLevels.makeSubstitution(getDefinition());
  }

  public void substSort(LevelSubstitution substitution) {
    // Only the inference variables of the definition being checked are substituted.
    // Terms of other definitions never contain them, so they are left unchanged,
    // and they must not be written since they are shared.
    Levels levels = myLevels.subst(substitution);
    if (levels != myLevels) {
      myLevels = levels;
    }
  }
}
