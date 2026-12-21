package org.arend.typechecking.doubleChecker;

import org.arend.core.definition.Definition;
import org.arend.ext.error.ErrorReporter;
import org.arend.naming.reference.LocatedReferable;
import org.arend.naming.reference.TCDefReferable;
import org.arend.server.ProgressReporter;
import org.arend.term.group.ConcreteGroup;
import org.arend.term.group.ConcreteStatement;
import org.arend.typechecking.error.local.LocalErrorReporter;
import org.jetbrains.annotations.NotNull;

public class CoreModuleChecker {
  private final ErrorReporter myErrorReporter;
  private final CoreDefinitionChecker myChecker;
  private final ProgressReporter<TCDefReferable> myProgressReporter;

  public CoreModuleChecker(ErrorReporter errorReporter) {
    this(errorReporter, ProgressReporter.empty());
  }

  public CoreModuleChecker(ErrorReporter errorReporter, @NotNull ProgressReporter<TCDefReferable> progressReporter) {
    myErrorReporter = errorReporter;
    myProgressReporter = progressReporter;
    myChecker = new CoreDefinitionChecker(errorReporter);
  }

  /** Checks a single definition, without the definitions nested in it. */
  public boolean checkDefinition(LocatedReferable ref) {
    if (!(ref instanceof TCDefReferable defRef)) return true;
    Definition def = defRef.getTypechecked();
    if (def == null) return true;

    myChecker.setErrorReporter(new LocalErrorReporter(ref, myErrorReporter));
    myProgressReporter.beginItem(defRef);
    try {
      return myChecker.check(def);
    } finally {
      myProgressReporter.endItem(defRef);
    }
  }

  public boolean checkGroup(ConcreteGroup group) {
    boolean ok = checkDefinition(group.referable());

    for (ConcreteStatement statement : group.statements()) {
      ConcreteGroup subgroup = statement.group();
      if (subgroup != null && !checkGroup(subgroup)) {
        ok = false;
      }
    }
    for (ConcreteGroup subgroup : group.dynamicGroups()) {
      if (!checkGroup(subgroup)) {
        ok = false;
      }
    }

    return ok;
  }
}
