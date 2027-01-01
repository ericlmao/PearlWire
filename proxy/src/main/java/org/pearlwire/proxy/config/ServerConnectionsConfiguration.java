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
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.velocitypowered.proxy.config.PlayerInfoForwarding;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;

/**
 * The {@code server-connections} section.
 *
 * @param loginTimeout how long a server can be silent while a player logs in to it
 * @param forwardingModes the player info forwarding mode of servers that don't use the one in {@code
 *     velocity.toml}, by their name in lower case
 */
public record ServerConnectionsConfiguration(Duration loginTimeout,
    Map<String, PlayerInfoForwarding> forwardingModes) {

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
        Duration.ofSeconds(reader.integer("login-timeout", 1, MAX_TIMEOUT)),
        readForwardingModes(config, reader));
  }

  private static Map<String, PlayerInfoForwarding> readForwardingModes(Config config,
      SectionReader reader) {
    String setting = reader.source("forwarding-modes");
    Map<String, PlayerInfoForwarding> modes =
        reader.table("forwarding-modes", value -> parseForwardingMode(setting, value));
    if (config.get(setting) instanceof UnmodifiableConfig table && table.size() != modes.size()) {
      throw new IllegalArgumentException(setting + " has more than one mode for the same server");
    }
    return modes;
  }

  private static PlayerInfoForwarding parseForwardingMode(String setting, Object value) {
    return Arrays.stream(PlayerInfoForwarding.values())
        .filter(mode -> mode.name().equalsIgnoreCase(value.toString()))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException(setting + " contains \"" + value
            + "\", but the modes have to be one of "
            + Arrays.toString(PlayerInfoForwarding.values())));
  }
}
