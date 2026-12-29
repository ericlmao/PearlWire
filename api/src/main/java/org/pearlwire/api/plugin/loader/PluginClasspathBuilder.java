/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.plugin.loader;

import java.nio.file.Path;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.pearlwire.api.plugin.loader.library.ClassPathLibrary;
import org.pearlwire.api.plugin.loader.library.LibraryStore;

/**
 * A mutable builder that may be used to collect and register all {@link ClassPathLibrary} instances
 * a {@link PluginLoader} aims to provide to its plugin at runtime.
 */
@ApiStatus.NonExtendable
public interface PluginClasspathBuilder {

  /**
   * Adds a new classpath library to this classpath builder.
   *
   * <p>As a builder, this method does not invoke {@link ClassPathLibrary#register(LibraryStore)} and
   * may hence be run without invoking potential IO performed by a {@link ClassPathLibrary} during
   * resolution.</p>
   *
   * <p>Libraries are loaded by a classloader of their own. The plugin and the plugins that depend on
   * it can use their classes, other plugins cannot.</p>
   *
   * @param classPathLibrary the library instance to add to this builder
   * @return self
   * @see org.pearlwire.api.plugin.loader.library.impl.JarLibrary
   * @see org.pearlwire.api.plugin.loader.library.impl.MavenLibraryResolver
   */
  @Contract("_ -> this")
  PluginClasspathBuilder addLibrary(ClassPathLibrary classPathLibrary);

  /**
   * Makes a jar part of the plugin itself. Its classes share the plugin's classloader, so they can
   * use the plugin's classes and every other plugin can use them.
   *
   * <p>Classes are looked up in the plugin jar first, then in these jars in the order they were
   * added. Use {@link #addLibrary(ClassPathLibrary)} for jars that don't need the plugin's
   * classes.</p>
   *
   * @param jar the jar to add
   * @return self
   * @throws IllegalArgumentException if {@code jar} is not an existing file
   */
  @Contract("_ -> this")
  PluginClasspathBuilder addToPluginClasspath(Path jar);

  /**
   * Gets the context of the plugin this classpath is built for.
   *
   * @return the plugin provider context
   */
  PluginProviderContext getContext();
}
