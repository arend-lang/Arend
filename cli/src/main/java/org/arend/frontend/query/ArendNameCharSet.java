package org.arend.frontend.query;

import org.arend.frontend.parser.ArendTokenizer;

import java.util.function.IntPredicate;

/**
 * The characters an Arend identifier may contain, at any position ({@code START_CHAR}
 * plus the continuation-only {@code [0-9']}). Read from the character classes of
 * {@link ArendTokenizer}, not hardcoded, so the lexer stays the single source of truth.
 * Shared by the pattern compiler and the find-usages boundary scan.
 */
public final class ArendNameCharSet {
  private ArendNameCharSet() {}

  public static final String ID_CHAR_CLASS = buildCharClass(ArendTokenizer::isIdChar);
  /** {@code START_CHAR} minus the ASCII letters and {@code -}. */
  public static final String SEP_CHAR_CLASS = buildCharClass(c ->
    ArendTokenizer.isStartChar(c) && !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '-'));

  /** True when {@code c} can appear in an Arend identifier. */
  public static boolean isIdChar(char c) {
    return ArendTokenizer.isIdChar(c);
  }

  /** A regex character class of the BMP characters that satisfy {@code predicate}, as ranges. */
  private static String buildCharClass(IntPredicate predicate) {
    StringBuilder sb = new StringBuilder("[");
    int c = 0;
    while (c <= Character.MAX_VALUE) {
      if (!predicate.test(c)) {
        c++;
        continue;
      }
      int start = c;
      while (c + 1 <= Character.MAX_VALUE && predicate.test(c + 1)) c++;
      sb.append("\\x{").append(Integer.toHexString(start)).append('}');
      if (c != start) sb.append("-\\x{").append(Integer.toHexString(c)).append('}');
      c++;
    }
    return sb.append(']').toString();
  }
}
