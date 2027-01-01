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
import com.velocitypowered.proxy.util.AddressUtil;
import java.net.InetSocketAddress;
import java.util.Map;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * The {@code shutdown-transfer} section.
 *
 * @param enabled whether players are sent to another proxy when this one shuts down
 * @param address where other proxies send their players to reach this one, or {@code null} if they
 *                don't send any
 */
public record ShutdownTransferConfiguration(boolean enabled, @Nullable InetSocketAddress address) {

  /**
   * Reads the section.
   *
   * @param config the configuration
   * @param defaults the default configuration, for settings that are missing
   * @return the section
   * @throws IllegalArgumentException if a setting has an invalid value
   */
  static ShutdownTransferConfiguration read(Config config, Config defaults) {
    SectionReader reader = new SectionReader("shutdown-transfer", config, defaults, Map.of());
    String address = reader.get("address");
    return new ShutdownTransferConfiguration(reader.get("enabled"),
        address.isBlank() ? null : parse(reader.source("address"), address.strip()));
  }

  private static InetSocketAddress parse(String setting, String value) {
    try {
      InetSocketAddress address = AddressUtil.parseAddress(value);
      if (address.getPort() != 0) {
        return address;
      }
    } catch (IllegalArgumentException | IllegalStateException e) {
      throw new IllegalArgumentException(invalid(setting, value), e);
    }
    throw new IllegalArgumentException(invalid(setting, value));
  }

  private static String invalid(String setting, String value) {
    return setting + " is \"" + value + "\", but has to be an address like play.example.com:25565";
  }
}
