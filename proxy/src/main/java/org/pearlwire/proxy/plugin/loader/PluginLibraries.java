/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.pearlwire.proxy.plugin.loader;

import java.io.Closeable;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * The libraries of one plugin. They have a classloader of their own, so that only the plugin and the
 * plugins that depend on it see them.
 */
public final class PluginLibraries implements Closeable {

  private final @Nullable URLClassLoader classLoader;
  private final Set<PluginLibraries> accessible;

  /**
   * Creates the libraries of a plugin.
   *
   * @param classLoader loads the libraries, {@code null} if the plugin has none
   * @param dependencies the libraries of the plugins this plugin depends on
   */
  PluginLibraries(@Nullable URLClassLoader classLoader, Collection<PluginLibraries> dependencies) {
    this.classLoader = classLoader;

    Set<PluginLibraries> transitive = new HashSet<>(dependencies);
    for (PluginLibraries dependency : dependencies) {
      transitive.addAll(dependency.accessible);
    }
    this.accessible = Set.copyOf(transitive);
  }

  /**
   * Creates the libraries of a plugin that has none and depends on no other plugin.
   *
   * @return the empty libraries
   */
  public static PluginLibraries none() {
    return new PluginLibraries(null, Set.of());
  }

  /**
   * Checks if the plugin of these libraries may use the libraries of another plugin.
   *
   * @param other the libraries of the other plugin
   * @return {@code true} if the other plugin is a direct or transitive dependency
   */
  public boolean canAccess(PluginLibraries other) {
    return this.accessible.contains(other);
  }

  /**
   * Loads a class from the libraries.
   *
   * @param name the binary name of the class
   * @return the class, or {@code null} if no library has it
   */
  public @Nullable Class<?> findClass(String name) {
    if (this.classLoader == null) {
      return null;
    }
    try {
      return this.classLoader.loadClass(name);
    } catch (ClassNotFoundException ignored) {
      return null;
    }
  }

  /**
   * Finds a resource in the libraries.
   *
   * @param name the name of the resource
   * @return the resource, or {@code null} if no library has it
   */
  public @Nullable URL findResource(String name) {
    return this.classLoader == null ? null : this.classLoader.findResource(name);
  }

  /**
   * Finds all resources with a name in the libraries.
   *
   * @param name the name of the resources
   * @return the resources
   * @throws IOException if the libraries could not be read
   */
  public Enumeration<URL> findResources(String name) throws IOException {
    return this.classLoader == null
        ? Collections.emptyEnumeration()
        : this.classLoader.findResources(name);
  }

  @Override
  public void close() throws IOException {
    if (this.classLoader != null) {
      this.classLoader.close();
    }
  }
}
