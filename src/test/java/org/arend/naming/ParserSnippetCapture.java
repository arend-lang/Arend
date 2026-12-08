package org.arend.naming;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Collects the texts that tests feed to the parser, for the parser equivalence harness (PARSER_PLAN.md, Phase 0).
 * It is off unless the system property {@code arend.parser.capture} names a directory; then every text is written
 * there once, as {@code <sha1>.<kind>.ard}, where the kind ({@code module}, {@code def} or {@code expr}) says which
 * entry rule parsed it.
 */
public final class ParserSnippetCapture {
  private static final String DIRECTORY = System.getProperty("arend.parser.capture");

  private ParserSnippetCapture() {}

  public static void capture(String kind, String text) {
    if (DIRECTORY == null || DIRECTORY.isEmpty()) {
      return;
    }
    try {
      byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
      String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
      Path dir = Paths.get(DIRECTORY);
      Files.createDirectories(dir);
      Path file = dir.resolve(hash + "." + kind + ".ard");
      if (!Files.exists(file)) {
        Files.write(file, bytes);
      }
    } catch (IOException | NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
