package org.arend.frontend.parser;

import java.util.HashMap;
import java.util.Map;

/**
 * Token kinds of {@link ArendTokenizer}. The names of the token classes (identifiers, numbers, universes, ...) are those
 * of the former ANTLR grammar; keywords and punctuation carry their text.
 */
public enum TokenKind {
  ID, INFIX, POSTFIX, NUMBER, NEGATIVE_NUMBER, STRING, INCOMPLETE_STRING,
  UNIVERSE, TRUNCATED_UNIVERSE, SET, CAT_UNIVERSE, INVALID_KEYWORD, ERROR_CHAR,

  LPAREN("("), RPAREN(")"), LBRACE("{"), RBRACE("}"), GOAL_START("{?"), COMMA(","), DOT("."), PIPE("|"),
  COLON(":"), COLON_PLUS(":+"), ARROW("->"), ARROW_PLUS("->+"), FAT_ARROW("=>"), FAT_ARROW_PLUS("=>+"),
  UNDERSCORE("_"), APPLY_HOLE("__"),

  OPEN("\\open"), IMPORT("\\import"), HIDING("\\hiding"), USING("\\using"), AS("\\as"), ATTR("\\attr"),
  PRIVATE("\\private"), PROTECTED("\\protected"), USE("\\use"),
  FUNC("\\func"), SFUNC("\\sfunc"), LEMMA("\\lemma"), TYPE("\\type"), COERCE("\\coerce"), LEVEL("\\level"), LEVEL_PLUS("\\level+"),
  AXIOM("\\axiom"), INSTANCE("\\instance"), CONS("\\cons"), CLASS("\\class"), RECORD("\\record"), DATA("\\data"),
  TRUNCATED("\\truncated"), MODULE("\\module"), META("\\meta"), WHERE("\\where"), WITH("\\with"), ELIM("\\elim"),
  COWITH("\\cowith"), EXTENDS("\\extends"), FIELD("\\field"), PROPERTY("\\property"), OVERRIDE("\\override"),
  DEFAULT("\\default"), CLASSIFYING("\\classifying"), NO_CLASSIFYING("\\noclassifying"), ALIAS("\\alias"),
  INFIX_KW("\\infix"), INFIXL("\\infixl"), INFIXR("\\infixr"), FIX("\\fix"), FIXL("\\fixl"), FIXR("\\fixr"),
  LET("\\let"), LETS("\\let!"), HAVE("\\have"), HAVES("\\have!"), IN("\\in"), STRICT("\\strict"),
  EVAL("\\eval"), PEVAL("\\peval"), BOX("\\box"), CASE("\\case"), SCASE("\\scase"), RETURN("\\return"),
  NEW("\\new"), PI("\\Pi"), SIGMA("\\Sigma"), SIGMA_PLUS("\\Sigma+"), LAM("\\lam"), PROP("\\Prop"), THIS("\\this"),
  SUC("\\suc"), MAX("\\max"),

  EOF;

  /** The text of a keyword or punctuation token (one of its spellings), or null for a token class. */
  public final String text;

  TokenKind() {
    text = null;
  }

  TokenKind(String text) {
    this.text = text;
  }

  private static final Map<String, TokenKind> KEYWORDS = new HashMap<>();

  static {
    for (TokenKind kind : values()) {
      if (kind.text != null && kind.text.startsWith("\\")) {
        KEYWORDS.put(kind.text, kind);
      }
    }
  }

  /** The keyword spelled exactly {@code text} (with its backslash), or null. */
  public static TokenKind keyword(String text) {
    return KEYWORDS.get(text);
  }

  public boolean isKeyword() {
    return text != null && text.startsWith("\\");
  }
}
