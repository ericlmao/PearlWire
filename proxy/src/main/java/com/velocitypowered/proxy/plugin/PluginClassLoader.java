/*
 * Copyright (C) 2018-2023 Velocity Contributors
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

package com.velocitypowered.proxy.plugin;

import com.velocitypowered.proxy.Velocity;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import org.pearlwire.proxy.plugin.loader.PluginLibraries;

/**
 * The per-plugin class loader.
 */
public class PluginClassLoader extends URLClassLoader {

  private static final Set<PluginClassLoader> loaders = new CopyOnWriteArraySet<>();

  static {
    ClassLoader.registerAsParallelCapable();
  }

  private final PluginLibraries libraries;

  public PluginClassLoader(URL[] urls) {
    this(urls, PluginLibraries.none());
  }

  public PluginClassLoader(URL[] urls, PluginLibraries libraries) {
    super(urls, Velocity.class.getClassLoader());
    this.libraries = libraries;
  }

  public void addToClassloaders() {
    loaders.add(this);
  }

  void addPath(Path path) {
    try {
      addURL(path.toUri().toURL());
    } catch (MalformedURLException e) {
      throw new AssertionError(e);
    }
  }

  @Override
  public void close() throws IOException {
    loaders.remove(this);
    try (libraries) {
      super.close();
    }
  }

  @Override
  public URL getResource(String name) {
    URL resource = super.getResource(name);
    return resource != null ? resource : libraries.findResource(name);
  }

  @Override
  public Enumeration<URL> getResources(String name) throws IOException {
    List<URL> resources = Collections.list(super.getResources(name));
    resources.addAll(Collections.list(libraries.findResources(name)));
    return Collections.enumeration(resources);
  }

  @Override
  protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
    return loadClass0(name, resolve, true, true);
  }

  private Class<?> loadClass0(String name, boolean resolve, boolean checkOther,
      boolean checkLibraries) throws ClassNotFoundException {
    try {
      return super.loadClass(name, resolve);
    } catch (ClassNotFoundException ignored) {
      // Ignored: we'll try others
    }

    if (checkLibraries) {
      Class<?> libraryClass = libraries.findClass(name);
      if (libraryClass != null) {
        return libraryClass;
      }
    }

    if (checkOther) {
      for (PluginClassLoader loader : loaders) {
        if (loader != this) {
          try {
            return loader.loadClass0(name, resolve, false,
                libraries.canAccess(loader.libraries));
          } catch (ClassNotFoundException ignored) {
            // We're trying others, safe to ignore
          }
        }
      }
    }

    throw new ClassNotFoundException(name);
  }
}
