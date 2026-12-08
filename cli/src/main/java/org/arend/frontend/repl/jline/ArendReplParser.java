package org.arend.frontend.repl.jline;

import org.arend.frontend.parser.ArendTokenizer;
import org.jetbrains.annotations.NotNull;
import org.jline.reader.CompletingParsedLine;
import org.jline.reader.ParsedLine;
import org.jline.reader.Parser;
import org.jline.reader.SyntaxError;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ArendReplParser implements Parser {
  public static final class ArendParsedLine implements CompletingParsedLine {
    private final int wordCursor;
    private final @NotNull List<@NotNull String> words;
    private final @NotNull String word;
    private final int wordIndex;
    private final @NotNull String line;
    private final int cursor;

    public ArendParsedLine(
      int wordCursor,
      @NotNull List<@NotNull String> words,
      @NotNull String word,
      int wordIndex,
      @NotNull String line,
      int cursor
    ) {
      this.wordCursor = wordCursor;
      this.words = words;
      this.word = word;
      this.wordIndex = wordIndex;
      this.line = line;
      this.cursor = cursor;
    }

    @Override
    public CharSequence escape(CharSequence charSequence, boolean b) {
      return charSequence;
    }

    @Override
    public int rawWordCursor() {
      return wordCursor;
    }

    @Override
    public int rawWordLength() {
      return word.length();
    }

    public int wordCursor() {
      return wordCursor;
    }

    public @NotNull List<@NotNull String> words() {
      return words;
    }

    @Override
    public @NotNull String word() {
      return word;
    }

    @Override
    public int wordIndex() {
      return wordIndex;
    }

    @Override
    public @NotNull String line() {
      return line;
    }

    @Override
    public int cursor() {
      return cursor;
    }
  }

  @Override
  public ParsedLine parse(String line, int cursor, ParseContext context) throws SyntaxError {
    if (line.isBlank()) return simplest(line, cursor, 0, Collections.emptyList());
    ArendTokenizer.Tokens tokens = ArendTokenizer.tokenize(line, (l, c, message) -> {});
    // Drop the EOF
    int size = tokens.size - 1;
    List<String> words = new ArrayList<>(size);
    for (int i = 0; i < size; i++) words.add(tokens.text(i));
    // The token under the cursor
    for (int i = 0; i < size; i++) {
      if (tokens.start(i) <= cursor && tokens.end(i) >= cursor) {
        return new ArendParsedLine(cursor - tokens.start(i), words, words.get(i), i, line, cursor);
      }
    }
    // In case we're in a whitespace or at the end
    for (int i = 0; i < size; i++) {
      if (tokens.start(i) >= cursor) {
        return new ArendParsedLine(Math.max(cursor - tokens.start(i), 0), words, words.get(i), size - 1, line, cursor);
      }
    }
    return simplest(line, cursor, size, words);
  }

  @NotNull private ArendParsedLine simplest(String line, int cursor, int wordIndex, List<@NotNull String> tokens) {
    return new ArendParsedLine(0, tokens, "", wordIndex, line, cursor);
  }
}