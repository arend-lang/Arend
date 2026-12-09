package org.arend.typechecking.order;

import org.arend.core.definition.Definition;
import org.arend.core.definition.FunctionDefinition;

import java.util.*;

/**
 * Minimization of sets of axioms.
 * An axiom can be implemented in terms of other axioms (see {@link FunctionDefinition#getAxiomImplementation()}).
 * A set of axioms {@code R} entails an axiom {@code x} if either {@code x} belongs to {@code R}
 * or {@code x} is implemented and every axiom of its implementation is entailed by {@code R}.
 */
public final class AxiomSets {
  private AxiomSets() {}

  public static boolean entails(Set<? extends FunctionDefinition> axioms, FunctionDefinition axiom) {
    return entails(axioms, axiom, new HashSet<>());
  }

  private static boolean entails(Set<? extends FunctionDefinition> axioms, FunctionDefinition axiom, Set<FunctionDefinition> visiting) {
    if (axioms.contains(axiom)) return true;
    Set<? extends FunctionDefinition> implementation = axiom.getAxiomImplementation();
    if (implementation == null || !visiting.add(axiom)) return false;
    try {
      for (FunctionDefinition dependency : implementation) {
        if (!entails(axioms, dependency, visiting)) return false;
      }
      return true;
    } finally {
      visiting.remove(axiom);
    }
  }

  /**
   * Removes from {@code axioms} the axioms that are entailed by the others.
   *
   * @param keep  an axiom that is never removed; may be null.
   * @return a new set that entails exactly the same axioms as {@code axioms}.
   */
  public static Set<FunctionDefinition> minimize(Collection<? extends FunctionDefinition> axioms, Definition keep) {
    List<FunctionDefinition> list = new ArrayList<>(axioms);
    if (list.size() > 1) list.sort(Comparator.comparing(axiom -> axiom.getRef().getRefLongName().toString()));
    Set<FunctionDefinition> result = new LinkedHashSet<>(list);
    for (FunctionDefinition axiom : list) {
      if (axiom == keep || axiom.getAxiomImplementation() == null) continue;
      result.remove(axiom);
      if (!entails(result, axiom)) {
        result.add(axiom);
      }
    }
    return result;
  }
}
