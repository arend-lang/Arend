package org.arend.frontend.parser;

import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.dfa.DFA;
import org.jetbrains.annotations.NotNull;

/**
 * Gives a parser its own prediction cache instead of the one ANTLR shares among all parsers of a grammar.
 * The shared cache is never cleared, and since several decisions of the Arend grammar need long lookahead,
 * it accumulates states for almost every distinct token sequence it has seen (about 850 MB for arend-lib).
 * A private cache is still reused within one input and is garbage collected with the parser.
 */
public final class PrivateDfaCache {
  private PrivateDfaCache() {}

  public static <P extends Parser> @NotNull P install(@NotNull P parser) {
    ATN atn = parser.getATN();
    DFA[] decisionToDFA = new DFA[atn.getNumberOfDecisions()];
    for (int i = 0; i < decisionToDFA.length; i++) {
      decisionToDFA[i] = new DFA(atn.getDecisionState(i), i);
    }
    parser.setInterpreter(new ParserATNSimulator(parser, atn, decisionToDFA, new PredictionContextCache()));
    return parser;
  }
}
