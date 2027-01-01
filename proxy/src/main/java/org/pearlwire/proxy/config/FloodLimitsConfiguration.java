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

/**
 * The {@code flood-limits} section. It limits how much work and memory a client can cause.
 *
 * @param pluginMessages how many plugin messages of a player can wait for plugins
 * @param pluginMessageSize how many KiB these messages can have together
 * @param chatPackets how many chat messages and commands of a player can wait for plugins
 * @param backendPings how many pings each server gets per second for ping passthrough
 */
public record FloodLimitsConfiguration(
    int pluginMessages,
    int pluginMessageSize,
    int chatPackets,
    int backendPings) {

  private static final int MAX_PACKETS = 1_000_000;
  private static final int MAX_SIZE = 1024 * 1024;

  /**
   * Reads the section.
   *
   * @param config the configuration
   * @param defaults the default configuration, for settings that are missing
   * @return the section
   * @throws IllegalArgumentException if a setting has an invalid value
   */
  static FloodLimitsConfiguration read(Config config, Config defaults) {
    SectionReader reader = new SectionReader("flood-limits", config, defaults, Map.of());
    return new FloodLimitsConfiguration(
        reader.integer("plugin-messages", 1, MAX_PACKETS),
        reader.integer("plugin-message-size", 1, MAX_SIZE),
        reader.integer("chat-packets", 1, MAX_PACKETS),
        reader.integer("backend-pings", 1, MAX_PACKETS));
  }
}
