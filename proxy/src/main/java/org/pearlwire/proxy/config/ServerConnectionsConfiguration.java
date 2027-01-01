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
import java.time.Duration;
import java.util.Map;

/**
 * The {@code server-connections} section.
 *
 * @param loginTimeout how long a server can be silent while a player logs in to it
 */
public record ServerConnectionsConfiguration(Duration loginTimeout) {

  private static final int MAX_TIMEOUT = 60 * 60;

  /**
   * Reads the section.
   *
   * @param config the configuration
   * @param defaults the default configuration, for settings that are missing
   * @return the section
   * @throws IllegalArgumentException if a setting has an invalid value
   */
  static ServerConnectionsConfiguration read(Config config, Config defaults) {
    SectionReader reader = new SectionReader("server-connections", config, defaults, Map.of());
    return new ServerConnectionsConfiguration(
        Duration.ofSeconds(reader.integer("login-timeout", 1, MAX_TIMEOUT)));
  }
}
