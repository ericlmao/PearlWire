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
 * The {@code server-notifier} section of {@code pearlwire.toml}. The messages use the MiniMessage
 * format. Empty ones are not sent.
 *
 * @param enabled whether players are told when servers go offline or come online
 * @param checkInterval the time between two checks of a server
 * @param failedChecks how many checks in a row have to fail before a server is offline
 * @param onlineMessage the message about a server that is online again
 * @param offlineMessage the message about a server that is offline
 */
public record ServerNotifierConfiguration(
    boolean enabled,
    Duration checkInterval,
    int failedChecks,
    String onlineMessage,
    String offlineMessage) {

  private static final int MAX_INTERVAL = 60 * 60;
  private static final int MAX_FAILED_CHECKS = 100;

  /**
   * Reads the section.
   *
   * @param config the configuration
   * @param defaults the default configuration, for settings that are missing
   * @return the section
   * @throws IllegalArgumentException if a setting has an invalid value
   */
  static ServerNotifierConfiguration read(Config config, Config defaults) {
    SectionReader reader = new SectionReader("server-notifier", config, defaults, Map.of());
    return new ServerNotifierConfiguration(
        reader.get("enabled"),
        Duration.ofSeconds(reader.integer("check-interval", 1, MAX_INTERVAL)),
        reader.integer("failed-checks", 1, MAX_FAILED_CHECKS),
        reader.miniMessage("messages.online"),
        reader.miniMessage("messages.offline"));
  }
}
