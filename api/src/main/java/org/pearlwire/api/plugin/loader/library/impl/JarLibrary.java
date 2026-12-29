/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.plugin.loader.library.impl;

import java.nio.file.Files;
import java.nio.file.Path;
import org.pearlwire.api.plugin.loader.library.ClassPathLibrary;
import org.pearlwire.api.plugin.loader.library.LibraryLoadingException;
import org.pearlwire.api.plugin.loader.library.LibraryStore;

/**
 * A simple jar library implementation of the {@link ClassPathLibrary} that allows
 * {@link org.pearlwire.api.plugin.loader.PluginLoader}s to append a jar stored on the local file
 * system into their runtime classloader.
 *
 * <p>An example creation of the jar library type may look like this:</p>
 *
 * <pre>{@code
 * JarLibrary customLibrary = new JarLibrary(Path.of("libs/custom-library-1.24.jar"));
 * }</pre>
 *
 * <p>resulting in a jar library that provides the jar at {@code libs/custom-library-1.24.jar} to the
 * plugins classloader at runtime.</p>
 *
 * <p>The jar library implementation will error if the file does not exist at the specified path.</p>
 */
public class JarLibrary implements ClassPathLibrary {

  private final Path path;

  /**
   * Creates a new jar library that references the jar file found at the provided path.
   *
   * @param path the path, relative to the JVMs start directory
   */
  public JarLibrary(Path path) {
    this.path = path;
  }

  @Override
  public void register(LibraryStore store) throws LibraryLoadingException {
    if (Files.notExists(this.path)) {
      throw new LibraryLoadingException("Could not find library at " + this.path);
    }

    store.addLibrary(this.path);
  }
}
