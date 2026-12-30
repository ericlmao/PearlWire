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

package org.pearlwire.proxy.plugin;

import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.proxy.plugin.loader.java.JavaPluginLoader;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Replaces installed plugins with the updates in the update folder, like Paper does. An update
 * belongs to the plugin with the same ID. This has to happen before the plugins are loaded.
 */
public final class PluginUpdater {

  private static final Logger logger = LogManager.getLogger(PluginUpdater.class);

  private final Path pluginDirectory;
  private final JavaPluginLoader loader;

  /**
   * Creates an updater.
   *
   * @param server the proxy
   * @param pluginDirectory the directory with the installed plugins
   */
  public PluginUpdater(ProxyServer server, Path pluginDirectory) {
    this.pluginDirectory = pluginDirectory;
    this.loader = new JavaPluginLoader(server, pluginDirectory);
  }

  /**
   * Installs all updates and removes them from the update folder. Updates that can't be installed
   * stay there, and the installed plugin is kept.
   *
   * @param updateFolder the name of the update folder in the plugin directory. Nothing happens if
   *                     it is empty or the folder doesn't exist
   */
  public void installUpdates(String updateFolder) {
    if (updateFolder.isEmpty()) {
      return;
    }

    try {
      Path updateDirectory = this.pluginDirectory.resolve(updateFolder);
      if (!Files.isDirectory(updateDirectory)) {
        return;
      }
      // Each plugin would be its own update and get deleted
      if (Files.isSameFile(updateDirectory, this.pluginDirectory)) {
        logger.error("Not updating plugins because {} is the plugin folder itself",
            updateDirectory);
        return;
      }

      Map<String, List<Path>> updates = findUpdates(updateDirectory);
      if (updates.isEmpty()) {
        return;
      }
      Map<String, List<Path>> installed = findInstalled();
      updates.forEach((id, jars) -> install(id, jars, installed.getOrDefault(id, List.of())));
    } catch (IOException | RuntimeException e) {
      // The proxy still has to load the plugins
      logger.error("Unable to install the plugin updates in {}", updateFolder, e);
    }
  }

  private Map<String, List<Path>> findUpdates(Path updateDirectory) throws IOException {
    Map<String, List<Path>> updates = new LinkedHashMap<>();
    for (Path jar : listJars(updateDirectory)) {
      // Opening the file fails if it is incomplete, for example because of a canceled upload
      try (JarFile ignored = new JarFile(jar.toFile())) {
        PluginDescription description = this.loader.loadCandidate(jar);
        updates.computeIfAbsent(description.getId(), id -> new ArrayList<>()).add(jar);
      } catch (Exception e) {
        logger.error("Unable to read plugin update {}", jar, e);
      }
    }
    return updates;
  }

  private Map<String, List<Path>> findInstalled() throws IOException {
    Map<String, List<Path>> installed = new LinkedHashMap<>();
    for (Path jar : listJars(this.pluginDirectory)) {
      try {
        PluginDescription description = this.loader.loadCandidate(jar);
        installed.computeIfAbsent(description.getId(), id -> new ArrayList<>()).add(jar);
      } catch (Exception e) {
        // The plugin manager reports this when it loads the plugins
        logger.debug("Unable to read plugin {}", jar, e);
      }
    }
    return installed;
  }

  private static List<Path> listJars(Path directory) throws IOException {
    List<Path> jars = new ArrayList<>();
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory,
        path -> Files.isRegularFile(path) && path.toString().endsWith(".jar"))) {
      stream.forEach(jars::add);
    }
    return jars;
  }

  private void install(String id, List<Path> updates, List<Path> installed) {
    if (installed.isEmpty()) {
      logger.warn("Not installing {} because no readable plugin with the ID {} is installed. Move "
          + "new plugins to {}", updates, id, this.pluginDirectory);
      return;
    }
    if (updates.size() > 1 || installed.size() > 1) {
      logger.error("Not updating plugin {} because several files have this ID. Installed: {}, "
          + "updates: {}", id, installed, updates);
      return;
    }

    Path plugin = installed.getFirst();
    Path update = updates.getFirst();
    try {
      replace(plugin, update);
    } catch (IOException e) {
      logger.error("Unable to update plugin {} with {}", id, update, e);
      return;
    }
    Path current = rename(plugin, update.getFileName());
    logger.info("Updated plugin {}: {} is now {}", id, plugin.getFileName(),
        current.getFileName());

    try {
      Files.delete(update);
    } catch (IOException e) {
      logger.error("Unable to delete {}. Delete it yourself, or it will be installed again the next "
          + "time the proxy starts", update, e);
    }
  }

  /** Replaces a plugin. The copy makes sure that the old file is kept if there is an error. */
  private static void replace(Path installed, Path update) throws IOException {
    Path copy = installed.resolveSibling(installed.getFileName() + ".update");
    try {
      Files.copy(update, copy, StandardCopyOption.REPLACE_EXISTING);
      Files.move(copy, installed, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(copy);
    }
  }

  /** Gives a plugin the file name of its update, unless another file has that name. */
  private static Path rename(Path installed, Path name) {
    Path target = installed.resolveSibling(name);
    if (Files.exists(target)) {
      return installed;
    }
    try {
      return Files.move(installed, target);
    } catch (IOException e) {
      logger.warn("Unable to rename {} to {}", installed, name, e);
      return installed;
    }
  }
}
