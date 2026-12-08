package org.arend.frontend.source;

import org.arend.ext.error.ErrorReporter;
import org.arend.frontend.parser.ArendParser;
import org.arend.ext.module.ModuleLocation;
import org.arend.module.error.ExceptionError;
import org.arend.source.Source;
import org.arend.term.group.ConcreteGroup;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Represents a source that loads a raw module from an {@link InputStream}.
 */
public abstract class StreamRawSource implements Source {
  private final ModuleLocation myModule;

  protected StreamRawSource(@NotNull ModuleLocation module) {
    myModule = module;
  }

  /**
   * Gets an input stream over this module's raw source bytes (UTF-8, matching the encoding
   * {@link #loadGroup} feeds to the parser). Public so the console query tools (e.g. {@code -fu})
   * can read source text through the {@link Source} abstraction — working for both file- and
   * zip-backed libraries — rather than reaching for the filesystem, which zip sources lack.
   *
   * @return an input stream from which the source will be loaded or null if some error occurred.
   */
  @NotNull
  public abstract InputStream getInputStream() throws IOException;

  @Override
  public @NotNull ModuleLocation getModule() {
    return myModule;
  }

  @Override
  public @Nullable ConcreteGroup loadGroup(@NotNull ErrorReporter errorReporter) {
    try {
      try (InputStream input = getInputStream()) {
        return ArendParser.parseModule(new String(input.readAllBytes(), StandardCharsets.UTF_8), myModule, errorReporter);
      }
    } catch (IOException e) {
      errorReporter.report(new ExceptionError(e, "loading", myModule.getModulePath()));
      return null;
    }
  }
}
