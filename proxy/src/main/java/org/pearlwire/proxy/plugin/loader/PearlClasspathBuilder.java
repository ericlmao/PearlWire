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

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.pearlwire.api.plugin.loader.PluginClasspathBuilder;
import org.pearlwire.api.plugin.loader.PluginProviderContext;
import org.pearlwire.api.plugin.loader.library.ClassPathLibrary;
import org.pearlwire.proxy.plugin.loader.library.PearlLibraryStore;

/**
 * Collects what a plugin loader adds to the classpath of its plugin. Adapted from Paper's
 * {@code PaperClasspathBuilder}.
 */
final class PearlClasspathBuilder implements PluginClasspathBuilder {

  private final List<ClassPathLibrary> libraries = new ArrayList<>();
  private final List<Path> pluginClasspath = new ArrayList<>();
  private final PluginProviderContext context;

  PearlClasspathBuilder(PluginProviderContext context) {
    this.context = context;
  }

  @Override
  public PluginClasspathBuilder addLibrary(ClassPathLibrary classPathLibrary) {
    this.libraries.add(checkNotNull(classPathLibrary, "classPathLibrary"));
    return this;
  }

  @Override
  public PluginClasspathBuilder addToPluginClasspath(Path jar) {
    checkNotNull(jar, "jar");
    checkArgument(Files.isRegularFile(jar), "Could not find jar file at %s", jar);
    this.pluginClasspath.add(jar);
    return this;
  }

  @Override
  public PluginProviderContext getContext() {
    return this.context;
  }

  List<Path> getPluginClasspath() {
    return List.copyOf(this.pluginClasspath);
  }

  /**
   * Resolves the libraries, which may download them.
   *
   * @return the jars of the libraries
   */
  List<Path> buildLibraryPaths() {
    PearlLibraryStore store = new PearlLibraryStore();
    for (ClassPathLibrary library : this.libraries) {
      library.register(store);
    }
    return store.getPaths();
  }
}
