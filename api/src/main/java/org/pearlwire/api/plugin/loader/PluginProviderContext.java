/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.plugin.loader;

import com.velocitypowered.api.plugin.PluginDescription;
import java.nio.file.Path;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.jetbrains.annotations.ApiStatus;

/**
 * Represents the context provided to a {@link PluginLoader}. It gives access to data that is
 * usually injected into the plugin's main class, which does not exist yet.
 */
@ApiStatus.NonExtendable
public interface PluginProviderContext {

  /**
   * Provides the plugin's description.
   *
   * @return the plugin's description
   */
  PluginDescription getDescription();

  /**
   * Provides the path to the data directory of the plugin. The directory may not exist.
   *
   * @return the previously described path
   */
  Path getDataDirectory();

  /**
   * Provides the logger used for this plugin.
   *
   * @return the logger instance
   */
  ComponentLogger getLogger();

  /**
   * Provides the path to the originating source of the plugin, such as the plugin's JAR file.
   *
   * @return the previously described path
   */
  Path getPluginSource();
}
