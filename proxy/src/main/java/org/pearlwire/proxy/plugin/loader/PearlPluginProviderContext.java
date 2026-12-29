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

import com.velocitypowered.api.plugin.PluginDescription;
import java.nio.file.Path;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.pearlwire.api.plugin.loader.PluginProviderContext;

/**
 * The context given to plugin loaders. Adapted from Paper's {@code PluginProviderContextImpl}.
 */
final class PearlPluginProviderContext implements PluginProviderContext {

  private final PluginDescription description;
  private final Path dataDirectory;
  private final ComponentLogger logger;
  private final Path pluginSource;

  PearlPluginProviderContext(PluginDescription description, Path dataDirectory,
      ComponentLogger logger, Path pluginSource) {
    this.description = description;
    this.dataDirectory = dataDirectory;
    this.logger = logger;
    this.pluginSource = pluginSource;
  }

  @Override
  public PluginDescription getDescription() {
    return this.description;
  }

  @Override
  public Path getDataDirectory() {
    return this.dataDirectory;
  }

  @Override
  public ComponentLogger getLogger() {
    return this.logger;
  }

  @Override
  public Path getPluginSource() {
    return this.pluginSource;
  }
}
