package org.arend.frontend.cli;

import org.arend.ext.error.GeneralError;

import java.util.ArrayList;
import java.util.List;

/** How many errors, goals and warnings were reported; {@link GeneralError.Level#INFO} is not counted. */
public final class DiagnosticCounts {
  private int myErrors;
  private int myGoals;
  private int myWarnings;

  public void add(GeneralError.Level level) {
    switch (level) {
      case ERROR -> myErrors++;
      case GOAL -> myGoals++;
      case WARNING, WARNING_UNUSED -> myWarnings++;
      case INFO -> {}
    }
  }

  public void add(DiagnosticCounts other) {
    myErrors += other.myErrors;
    myGoals += other.myGoals;
    myWarnings += other.myWarnings;
  }

  public int getErrors() {
    return myErrors;
  }

  public int getGoals() {
    return myGoals;
  }

  public int getWarnings() {
    return myWarnings;
  }

  public boolean isEmpty() {
    return myErrors == 0 && myGoals == 0 && myWarnings == 0;
  }

  /** For example, {@code 3 errors, 1 goal}; empty if there is nothing to show. */
  @Override
  public String toString() {
    List<String> parts = new ArrayList<>(3);
    addPart(parts, myErrors, "error");
    addPart(parts, myGoals, "goal");
    addPart(parts, myWarnings, "warning");
    return String.join(", ", parts);
  }

  private static void addPart(List<String> parts, int count, String name) {
    if (count > 0) parts.add(count + " " + name + (count == 1 ? "" : "s"));
  }
}
