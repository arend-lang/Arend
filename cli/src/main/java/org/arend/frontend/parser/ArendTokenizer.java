package org.arend.frontend.parser;

import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/**
 * The lexer of Arend. It produces the token stream that the former ANTLR lexer ({@code Arend.g4}) produced on its default
 * channel: whitespace and comments are dropped, and every other character belongs to a token, if only to
 * {@link TokenKind#ERROR_CHAR}. Ties between rules are broken as in ANTLR: the longest match wins, and among matches of
 * the same length keywords and punctuation win over identifiers.
 *
 * <p>Lines are 1-based and columns 0-based, both counted in code points, as ANTLR's {@code Token.getLine()} and
 * {@code getCharPositionInLine()}.
 */
public final class ArendTokenizer {
  public static final String UNCLOSED_COMMENT_MESSAGE = "Unclosed comment ('{-' opens a comment even inside a comment; write '{ -' to start an implicit argument with '-')";

  /** Receives lexical errors; the position is that of the start of the offending comment. */
  public interface ErrorListener {
    void error(int line, int column, String message);
  }

  /** The tokens of a text; the last one is always {@link TokenKind#EOF}. */
  public static final class Tokens {
    public final String text;
    public final int size;
    private final TokenKind[] myKinds;
    private final int[] myStarts;
    private final int[] myEnds;
    private final int[] myLines;
    private final int[] myColumns;

    private Tokens(String text, int size, TokenKind[] kinds, int[] starts, int[] ends, int[] lines, int[] columns) {
      this.text = text;
      this.size = size;
      myKinds = kinds;
      myStarts = starts;
      myEnds = ends;
      myLines = lines;
      myColumns = columns;
    }

    public TokenKind kind(int i) {
      return myKinds[Math.min(i, size - 1)];
    }

    /** The start offset of a token in {@link #text} (UTF-16 units). */
    public int start(int i) {
      return myStarts[Math.min(i, size - 1)];
    }

    public int end(int i) {
      return myEnds[Math.min(i, size - 1)];
    }

    public int line(int i) {
      return myLines[Math.min(i, size - 1)];
    }

    public int column(int i) {
      return myColumns[Math.min(i, size - 1)];
    }

    public String text(int i) {
      i = Math.min(i, size - 1);
      return text.substring(myStarts[i], myEnds[i]);
    }
  }

  private final String myText;
  private final ErrorListener myErrorListener;
  private int myPos;
  private int myLine = 1;
  private int myColumn;

  private int mySize;
  private TokenKind[] myKinds;
  private int[] myStarts;
  private int[] myEnds;
  private int[] myLines;
  private int[] myColumns;

  private ArendTokenizer(String text, ErrorListener errorListener) {
    myText = text;
    myErrorListener = errorListener;
    int capacity = Math.max(16, text.length() / 4);
    myKinds = new TokenKind[capacity];
    myStarts = new int[capacity];
    myEnds = new int[capacity];
    myLines = new int[capacity];
    myColumns = new int[capacity];
  }

  public static @NotNull Tokens tokenize(@NotNull String text, ErrorListener errorListener) {
    ArendTokenizer tokenizer = new ArendTokenizer(text, errorListener);
    tokenizer.run();
    return new Tokens(text, tokenizer.mySize, tokenizer.myKinds, tokenizer.myStarts, tokenizer.myEnds, tokenizer.myLines, tokenizer.myColumns);
  }

  // Character classes of the grammar

  /** {@code START_CHAR} of the grammar: the characters an identifier may start with. */
  public static boolean isStartChar(int c) {
    return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_' ||
      c >= 0x2200 && c <= 0x22FF || c >= 0x2A00 && c <= 0x2AFF ||
      c < 128 && "~!@#$%^&*-+=<>?/|:[]".indexOf(c) >= 0;
  }

  /** The characters that may continue an identifier. */
  public static boolean isIdChar(int c) {
    return isStartChar(c) || c >= '0' && c <= '9' || c == '\'';
  }

  private static boolean isDigit(int c) {
    return c >= '0' && c <= '9';
  }

  private int charAt(int offset) {
    return offset < myText.length() ? myText.codePointAt(offset) : -1;
  }

  /** The end offset of the identifier that starts at {@code offset} with a start character. */
  private int idEnd(int offset) {
    offset += Character.charCount(myText.codePointAt(offset));
    while (offset < myText.length()) {
      int c = myText.codePointAt(offset);
      if (!isIdChar(c)) break;
      offset += Character.charCount(c);
    }
    return offset;
  }

  private int digitsEnd(int offset) {
    while (offset < myText.length() && isDigit(myText.charAt(offset))) offset++;
    return offset;
  }

  /** Moves to {@code end}, updating the line and column. */
  private void advance(int end) {
    while (myPos < end) {
      int c = myText.codePointAt(myPos);
      myPos += Character.charCount(c);
      if (c == '\n') {
        myLine++;
        myColumn = 0;
      } else {
        myColumn++;
      }
    }
  }

  private void add(TokenKind kind, int end) {
    if (mySize == myKinds.length) {
      int capacity = mySize * 2;
      myKinds = Arrays.copyOf(myKinds, capacity);
      myStarts = Arrays.copyOf(myStarts, capacity);
      myEnds = Arrays.copyOf(myEnds, capacity);
      myLines = Arrays.copyOf(myLines, capacity);
      myColumns = Arrays.copyOf(myColumns, capacity);
    }
    myKinds[mySize] = kind;
    myStarts[mySize] = myPos;
    myEnds[mySize] = end;
    myLines[mySize] = myLine;
    myColumns[mySize] = myColumn;
    mySize++;
    advance(end);
  }

  private void run() {
    int length = myText.length();
    while (myPos < length) {
      int c = myText.codePointAt(myPos);
      int next = charAt(myPos + Character.charCount(c));
      switch (c) {
        case ' ', '\t', '\r', '\n' -> advance(myPos + 1);
        case '{' -> {
          if (next == '-') {
            blockComment();
          } else if (next == '?') {
            add(TokenKind.GOAL_START, myPos + 2);
          } else {
            add(TokenKind.LBRACE, myPos + 1);
          }
        }
        case '}' -> add(TokenKind.RBRACE, myPos + 1);
        case '(' -> add(TokenKind.LPAREN, myPos + 1);
        case ')' -> add(TokenKind.RPAREN, myPos + 1);
        case ',' -> add(TokenKind.COMMA, myPos + 1);
        case '.' -> add(TokenKind.DOT, myPos + 1);
        case '"' -> string();
        case '`' -> {
          if (next >= 0 && isStartChar(next)) {
            int end = idEnd(myPos + 1);
            if (end < length && myText.charAt(end) == '`') {
              add(TokenKind.INFIX, end + 1);
            } else {
              add(TokenKind.POSTFIX, end);
            }
          } else {
            add(TokenKind.ERROR_CHAR, myPos + 1);
          }
        }
        case '\\' -> backslash(next);
        default -> {
          if (isDigit(c)) {
            add(TokenKind.NUMBER, digitsEnd(myPos));
          } else if (isStartChar(c)) {
            symbolOrId(c, next);
          } else {
            add(TokenKind.ERROR_CHAR, myPos + Character.charCount(c));
          }
        }
      }
    }
    add(TokenKind.EOF, myPos);
  }

  private void blockComment() {
    int startLine = myLine;
    int startColumn = myColumn;
    int offset = myPos + 2;
    int depth = 0;
    int length = myText.length();
    while (true) {
      if (offset >= length) {
        advance(length);
        if (myErrorListener != null) {
          myErrorListener.error(startLine, startColumn, UNCLOSED_COMMENT_MESSAGE);
        }
        return;
      }
      char c = myText.charAt(offset);
      char next = offset + 1 < length ? myText.charAt(offset + 1) : 0;
      if (c == '{' && next == '-') {
        depth++;
        offset += 2;
      } else if (c == '-' && next == '}') {
        offset += 2;
        if (depth-- == 0) {
          advance(offset);
          return;
        }
      } else {
        offset++;
      }
    }
  }

  /** {@code STRING} or {@code INCOMPLETE_STRING}: a string ends before a line break or an invalid escape sequence. */
  private void string() {
    int offset = myPos + 1;
    int length = myText.length();
    while (offset < length) {
      char c = myText.charAt(offset);
      if (c == '"') {
        add(TokenKind.STRING, offset + 1);
        return;
      }
      if (c == '\r' || c == '\n') break;
      if (c == '\\') {
        int end = escapeEnd(offset);
        if (end < 0) break;
        offset = end;
      } else {
        offset++;
      }
    }
    add(TokenKind.INCOMPLETE_STRING, offset);
  }

  private static boolean isOctDigit(int c) {
    return c >= '0' && c <= '8';
  }

  private static boolean isHexDigit(int c) {
    return c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F';
  }

  /** The end of the escape sequence that starts with the backslash at {@code offset}, or -1. */
  private int escapeEnd(int offset) {
    int c = charAt(offset + 1);
    if (c < 0) return -1;
    if ("btnfr\"'\\".indexOf(c) >= 0) return offset + 2;
    if (isOctDigit(c)) {
      int end = offset + 2;
      if (isOctDigit(charAt(end))) {
        end++;
        if (c <= '3' && isOctDigit(charAt(end))) end++;
      }
      return end;
    }
    if (c == 'u') {
      int end = offset + 2;
      while (charAt(end) == 'u') end++;
      for (int i = 0; i < 4; i++) {
        if (!isHexDigit(charAt(end + i))) return -1;
      }
      return end + 4;
    }
    return -1;
  }

  private void backslash(int next) {
    int length = myText.length();
    if (isDigit(next)) {
      // TRUNCATED_UNIVERSE : '\\' NUMBER '-Type' [0-9]*
      int end = digitsEnd(myPos + 1);
      if (myText.startsWith("-Type", end)) {
        add(TokenKind.TRUNCATED_UNIVERSE, digitsEnd(end + 5));
      } else {
        add(TokenKind.ERROR_CHAR, myPos + 1);
      }
      return;
    }
    if (next < 0 || !isStartChar(next)) {
      add(TokenKind.ERROR_CHAR, myPos + 1);
      return;
    }

    int end = idEnd(myPos + 1);
    String word = myText.substring(myPos, end);
    if (end < length && myText.charAt(end) == '⁺' && (word.equals("\\level") || word.equals("\\Sigma"))) {
      add(word.equals("\\level") ? TokenKind.LEVEL_PLUS : TokenKind.SIGMA_PLUS, end + 1);
      return;
    }
    TokenKind keyword = TokenKind.keyword(word);
    if (keyword != null) {
      add(keyword, end);
      return;
    }
    TokenKind universe = universeKind(word);
    add(universe != null ? universe : TokenKind.INVALID_KEYWORD, end);
  }

  /** {@code \Type}, {@code \Set} or {@code \Cat} followed by digits. */
  private static TokenKind universeKind(String word) {
    String prefix;
    TokenKind kind;
    if (word.startsWith("\\Type")) {
      prefix = "\\Type";
      kind = TokenKind.UNIVERSE;
    } else if (word.startsWith("\\Set")) {
      prefix = "\\Set";
      kind = TokenKind.SET;
    } else if (word.startsWith("\\Cat")) {
      prefix = "\\Cat";
      kind = TokenKind.CAT_UNIVERSE;
    } else {
      return null;
    }
    for (int i = prefix.length(); i < word.length(); i++) {
      if (!isDigit(word.charAt(i))) return null;
    }
    return kind;
  }

  /** An identifier, a symbol spelled with identifier characters, a negative number or a line comment. */
  private void symbolOrId(int c, int next) {
    int length = myText.length();
    if (c == '-' && isDigit(next)) {
      int numberEnd = digitsEnd(myPos + 1);
      int end = idEnd(myPos);
      add(end > numberEnd ? TokenKind.ID : TokenKind.NEGATIVE_NUMBER, end);
      return;
    }
    if (c == '-' && next == '-') {
      // LINE_COMMENT : '--' '-'* (~[START_CHAR 0-9 ' \r \n] ~[\r\n]* | )
      int dashesEnd = myPos + 2;
      while (dashesEnd < length && myText.charAt(dashesEnd) == '-') dashesEnd++;
      int after = charAt(dashesEnd);
      if (after < 0 || after == '\r' || after == '\n') {
        advance(dashesEnd);
        return;
      }
      if (!isIdChar(after)) {
        int end = dashesEnd;
        while (end < length && myText.charAt(end) != '\r' && myText.charAt(end) != '\n') end++;
        advance(end);
        return;
      }
      add(TokenKind.ID, idEnd(myPos));
      return;
    }

    int end = idEnd(myPos);
    boolean superscriptPlus = end < length && myText.charAt(end) == '⁺';
    switch (end - myPos) {
      case 1 -> {
        if (c == ':') {
          if (superscriptPlus) add(TokenKind.COLON_PLUS, end + 1);
          else add(TokenKind.COLON, end);
          return;
        }
        if (c == '|') {
          add(TokenKind.PIPE, end);
          return;
        }
        if (c == '_') {
          add(TokenKind.UNDERSCORE, end);
          return;
        }
      }
      case 2 -> {
        String word = myText.substring(myPos, end);
        switch (word) {
          case ":+" -> { add(TokenKind.COLON_PLUS, end); return; }
          case "__" -> { add(TokenKind.APPLY_HOLE, end); return; }
          case "->" -> { add(superscriptPlus ? TokenKind.ARROW_PLUS : TokenKind.ARROW, superscriptPlus ? end + 1 : end); return; }
          case "=>" -> { add(superscriptPlus ? TokenKind.FAT_ARROW_PLUS : TokenKind.FAT_ARROW, superscriptPlus ? end + 1 : end); return; }
          default -> {}
        }
      }
      case 3 -> {
        String word = myText.substring(myPos, end);
        if (word.equals("->+")) {
          add(TokenKind.ARROW_PLUS, end);
          return;
        }
        if (word.equals("=>+")) {
          add(TokenKind.FAT_ARROW_PLUS, end);
          return;
        }
      }
      default -> {}
    }
    add(TokenKind.ID, end);
  }
}
