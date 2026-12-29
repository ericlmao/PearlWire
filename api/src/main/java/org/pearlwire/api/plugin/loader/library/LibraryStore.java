/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.plugin.loader.library;

import java.nio.file.Path;
import org.jetbrains.annotations.ApiStatus;

/**
 * Represents a storage that stores library jars.
 *
 * <p>The library store api allows plugins to register specific dependencies into their runtime
 * classloader when their {@link org.pearlwire.api.plugin.loader.PluginLoader} is processed.</p>
 *
 * @see org.pearlwire.api.plugin.loader.PluginLoader
 */
@ApiStatus.NonExtendable
public interface LibraryStore {

  /**
   * Adds the provided library path to this library store.
   *
   * @param library path to the libraries jar file on the disk
   */
  void addLibrary(Path library);
}
