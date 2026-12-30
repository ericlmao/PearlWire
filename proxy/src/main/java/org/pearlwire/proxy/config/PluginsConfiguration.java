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

package org.pearlwire.proxy.config;

import com.electronwill.nightconfig.core.Config;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The {@code plugins} section of {@code pearlwire.toml}.
 *
 * @param updateFolder the name of the folder for plugin updates inside the plugins folder, or an
 *                     empty string if the proxy doesn't install updates
 */
public record PluginsConfiguration(String updateFolder) {

  // The plugins folder itself has to be rejected, or its plugins would be their own updates
  private static final Pattern INVALID_FOLDER = Pattern.compile("\\s+|\\.{1,2}|.*[/\\\\:].*");

  /**
   * Reads the section.
   *
   * @param config the configuration
   * @param defaults the default configuration, for settings that are missing
   * @return the section
   * @throws IllegalArgumentException if a setting has an invalid value
   */
  static PluginsConfiguration read(Config config, Config defaults) {
    SectionReader reader = new SectionReader("plugins", config, defaults, Map.of());
    String updateFolder = reader.get("update-folder");
    if (INVALID_FOLDER.matcher(updateFolder).matches()) {
      throw new IllegalArgumentException(
          reader.source("update-folder") + " has to be the name of a folder, not a path");
    }
    return new PluginsConfiguration(updateFolder);
  }
}
