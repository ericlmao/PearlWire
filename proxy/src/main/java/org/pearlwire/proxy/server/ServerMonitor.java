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

package org.pearlwire.proxy.server;

import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.PingOptions;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Pings servers to find out if they are online and have space.
 */
public final class ServerMonitor {

  private static final Duration INTERVAL = Duration.ofSeconds(2);
  private static final Duration TIMEOUT = Duration.ofSeconds(3);
  /** How long the result of a ping is used if there is no newer one. */
  static final Duration MAX_AGE = INTERVAL.plus(TIMEOUT).plusSeconds(1);

  private final ProxyServer proxy;
  private final LongSupplier clock;
  private final Map<String, Long> lastPings = new ConcurrentHashMap<>();
  private final Map<String, Sample> samples = new ConcurrentHashMap<>();

  /**
   * Creates a monitor that has not pinged any servers yet.
   *
   * @param proxy the proxy that has the servers
   * @param clock returns the current time in milliseconds
   */
  public ServerMonitor(ProxyServer proxy, LongSupplier clock) {
    this.proxy = proxy;
    this.clock = clock;
  }

  /**
   * Pings the servers that were not pinged recently.
   *
   * @param servers the names of the servers
   */
  public void refresh(Collection<String> servers) {
    long now = this.clock.getAsLong();
    for (String name : servers) {
      Long lastPing = this.lastPings.get(name);
      if (lastPing == null || now - lastPing >= INTERVAL.toMillis()) {
        this.lastPings.put(name, now);
        this.proxy.getServer(name).ifPresentOrElse(server -> ping(name, server, now),
            () -> this.samples.put(name, Sample.offline(now)));
      }
    }
  }

  private void ping(String name, RegisteredServer server, long now) {
    // The timeout of the ping itself doesn't cover every failure
    server.ping(PingOptions.builder().timeout(TIMEOUT).build())
        .orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
        .whenComplete((ping, failure) -> this.samples.put(name,
            failure == null ? Sample.online(now, server, ping) : Sample.offline(now)));
  }

  /**
   * Finds the servers that are online.
   *
   * @param servers the names of the servers
   * @param maxPlayers the configured player limits
   * @return the servers that are online
   */
  public List<ServerCapacity> findOnline(List<String> servers, Map<String, Integer> maxPlayers) {
    return servers.stream()
        .map(name -> {
          Sample sample = recentSample(name);
          return sample == null || !sample.online() ? null : new ServerCapacity(name,
              sample.players(),
              Math.min(sample.maxPlayers(), maxPlayers.getOrDefault(name, Integer.MAX_VALUE)),
              this.clock.getAsLong() - sample.time());
        })
        .filter(Objects::nonNull)
        .toList();
  }

  /**
   * Checks if all servers are known to be offline.
   *
   * @param servers the names of the servers
   * @return {@code false} if a server is online or was not pinged yet
   */
  public boolean areOffline(List<String> servers) {
    return servers.stream().map(this::recentSample)
        .allMatch(sample -> sample != null && !sample.online());
  }

  private @Nullable Sample recentSample(String name) {
    Sample sample = this.samples.get(name);
    return sample != null && this.clock.getAsLong() - sample.time() <= MAX_AGE.toMillis()
        ? sample : null;
  }

  /**
   * The result of a ping.
   *
   * @param time when the ping started
   * @param players how many players are on the server
   * @param maxPlayers how many players fit on the server
   * @param online whether the server has answered
   */
  private record Sample(long time, int players, int maxPlayers, boolean online) {

    private static Sample online(long time, RegisteredServer server, ServerPing ping) {
      // Servers can hide their players
      return ping.getPlayers()
          .map(players -> new Sample(time, players.getOnline(), players.getMax(), true))
          .orElseGet(() -> new Sample(time, server.getPlayersConnected().size(),
              Integer.MAX_VALUE, true));
    }

    private static Sample offline(long time) {
      return new Sample(time, 0, 0, false);
    }
  }
}
