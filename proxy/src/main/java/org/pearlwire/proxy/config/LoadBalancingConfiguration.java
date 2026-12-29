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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The {@code load-balancing} section of {@code pearlwire.toml}.
 *
 * @param strategy how to choose a server
 * @param servers the lowercase names of the servers, or empty if load balancing is off
 */
public record LoadBalancingConfiguration(Strategy strategy, List<String> servers) {

  /**
   * Reads the section.
   *
   * @param config the configuration
   * @return the section
   * @throws IllegalArgumentException if a setting has an invalid value
   */
  static LoadBalancingConfiguration read(Config config) {
    return new LoadBalancingConfiguration(
        readStrategy(config.getOrElse("load-balancing.strategy", Strategy.LEAST_FULL.name())),
        readServers(config.getOrElse("load-balancing.servers", List.of())));
  }

  private static Strategy readStrategy(Object value) {
    return Arrays.stream(Strategy.values())
        .filter(strategy -> strategy.name().equalsIgnoreCase(value.toString()))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("load-balancing.strategy is \"" + value
            + "\", but has to be one of " + Arrays.toString(Strategy.values())));
  }

  private static List<String> readServers(Object value) {
    if (!(value instanceof List<?> servers)) {
      throw new IllegalArgumentException("load-balancing.servers has to be a list of servers");
    }
    return servers.stream().map(server -> server.toString().toLowerCase(Locale.ROOT)).distinct()
        .toList();
  }

  /** How to choose one of the servers that are online. */
  public enum Strategy {
    /** Any server, no matter how many players it has. */
    RANDOM,
    /** The server with the smallest share of its slots in use. */
    LEAST_FULL
  }
}
