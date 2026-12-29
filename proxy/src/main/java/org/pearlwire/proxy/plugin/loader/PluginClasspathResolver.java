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

import com.velocitypowered.api.plugin.InvalidPluginException;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.meta.PluginDependency;
import com.velocitypowered.proxy.Velocity;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.repository.RemoteRepository;
import org.pearlwire.api.plugin.loader.PluginLoader;
import org.pearlwire.api.plugin.loader.library.impl.MavenLibraryResolver;
import org.pearlwire.proxy.plugin.loader.library.PearlLibraryStore;

/**
 * Builds the classpath of plugins: runs the plugin's loader and downloads the libraries it declares.
 *
 * <p>Plugins must be resolved after the plugins they depend on. The behavior follows Paper's
 * {@code PaperPluginProviderFactory} and {@code LibraryLoader}.</p>
 */
public final class PluginClasspathResolver {

  private static final ClassLoader PROXY_CLASS_LOADER = Velocity.class.getClassLoader();

  private final Path pluginDirectory;
  private final Map<String, PluginLibraries> librariesByPluginId = new HashMap<>();

  public PluginClasspathResolver(Path pluginDirectory) {
    this.pluginDirectory = pluginDirectory;
  }

  /**
   * Builds the classpath of a plugin.
   *
   * @param plugin the plugin
   * @param loaderClass the class name of its loader, {@code null} if it has none
   * @param declaredLibraries the Maven coordinates of the libraries it declares
   * @return the classpath
   * @throws InvalidPluginException if the plugin has no source or its loader can't be created
   * @throws IOException if the plugin jar can't be read
   */
  public PluginClasspath resolve(PluginDescription plugin, @Nullable String loaderClass,
      List<String> declaredLibraries) throws InvalidPluginException, IOException {
    Path source = plugin.getSource().orElseThrow(
        () -> new InvalidPluginException("Description provided does not have a source path"));
    ComponentLogger logger = ComponentLogger.logger(plugin.getId());

    List<Path> pluginJars = new ArrayList<>();
    pluginJars.add(source);
    List<Path> libraryJars = new ArrayList<>();

    if (loaderClass != null) {
      PearlClasspathBuilder builder = new PearlClasspathBuilder(new PearlPluginProviderContext(
          plugin, this.pluginDirectory.resolve(plugin.getId()), logger, source));
      // The libraries are resolved before the classloader closes, as they may be classes of the plugin
      try (URLClassLoader classLoader = new URLClassLoader(source.getFileName().toString(),
          toUrls(List.of(source)), PROXY_CLASS_LOADER)) {
        createLoader(loaderClass, classLoader).classloader(builder);
        libraryJars.addAll(builder.buildLibraryPaths());
      }
      pluginJars.addAll(builder.getPluginClasspath());
    }

    if (!declaredLibraries.isEmpty()) {
      logger.info("Loading {} libraries... please wait", declaredLibraries.size());
      libraryJars.addAll(downloadLibraries(declaredLibraries));
    }
    libraryJars.forEach(library -> logger.info("Loaded library {}", library));

    URLClassLoader libraryLoader = libraryJars.isEmpty() ? null : new URLClassLoader(
        plugin.getId() + "-libraries", toUrls(libraryJars), PROXY_CLASS_LOADER);
    PluginLibraries libraries = new PluginLibraries(libraryLoader, findDependencyLibraries(plugin));
    this.librariesByPluginId.put(plugin.getId(), libraries);
    plugin.getProvidedIds().forEach(id -> this.librariesByPluginId.putIfAbsent(id, libraries));

    return new PluginClasspath(List.of(toUrls(pluginJars)), libraries);
  }

  private List<PluginLibraries> findDependencyLibraries(PluginDescription plugin) {
    return plugin.getDependencies().stream()
        .map(PluginDependency::getId)
        .map(this.librariesByPluginId::get)
        .filter(Objects::nonNull)
        .toList();
  }

  private static List<Path> downloadLibraries(List<String> coordinates) {
    MavenLibraryResolver resolver = new MavenLibraryResolver();
    resolver.addRepository(new RemoteRepository.Builder("central", "default",
        MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR).build());
    for (String library : coordinates) {
      resolver.addDependency(new Dependency(new DefaultArtifact(library), null));
    }

    PearlLibraryStore store = new PearlLibraryStore();
    resolver.register(store);
    return store.getPaths();
  }

  private static PluginLoader createLoader(String className, ClassLoader classLoader)
      throws InvalidPluginException {
    try {
      Class<?> loaderClass = Class.forName(className, true, classLoader);
      if (!PluginLoader.class.isAssignableFrom(loaderClass)) {
        throw new InvalidPluginException("Plugin loader " + className + " does not implement "
            + PluginLoader.class.getName());
      }

      Constructor<? extends PluginLoader> constructor =
          loaderClass.asSubclass(PluginLoader.class).getDeclaredConstructor();
      constructor.setAccessible(true); // Allow non-public constructors
      return constructor.newInstance();
    } catch (InvocationTargetException e) {
      throw new InvalidPluginException("Can't create plugin loader " + className, e.getCause());
    } catch (ReflectiveOperationException e) {
      throw new InvalidPluginException("Can't create plugin loader " + className, e);
    }
  }

  private static URL[] toUrls(List<Path> paths) throws MalformedURLException {
    URL[] urls = new URL[paths.size()];
    for (int i = 0; i < urls.length; i++) {
      urls[i] = paths.get(i).toUri().toURL();
    }
    return urls;
  }
}
