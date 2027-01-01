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

package org.pearlwire.proxy.connection.util;

import com.github.benmanes.caffeine.cache.AsyncCache;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.PingOptions;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import com.velocitypowered.proxy.util.except.QuietRuntimeException;
import io.netty.channel.EventLoop;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Pings servers for ping passthrough. Equal pings share the answer of the server for a second, and
 * each server only gets a limited number of pings, so a flood of pings doesn't reach the servers.
 */
public final class BackendPings {

  private static final Duration ANSWER_LIFETIME = Duration.ofSeconds(1);
  private static final QuietRuntimeException NO_ANSWER =
      new QuietRuntimeException("No answer from the server");

  private final IntSupplier maxPingsPerSecond;
  private final Ticker ticker;
  private final AsyncCache<Key, Optional<ServerPing>> answers;
  private final Cache<ServerInfo, Window> windows;

  /**
   * Creates an instance.
   *
   * @param maxPingsPerSecond how many pings each server gets per second
   */
  public BackendPings(IntSupplier maxPingsPerSecond) {
    this(maxPingsPerSecond, Ticker.systemTicker());
  }

  BackendPings(IntSupplier maxPingsPerSecond, Ticker ticker) {
    this.maxPingsPerSecond = maxPingsPerSecond;
    this.ticker = ticker;
    this.answers = Caffeine.newBuilder()
        .ticker(ticker)
        .expireAfterWrite(ANSWER_LIFETIME)
        .buildAsync();
    this.windows = Caffeine.newBuilder()
        .ticker(ticker)
        .expireAfterAccess(Duration.ofMinutes(1))
        .build();
  }

  /**
   * Pings a server, or uses its answer to an equal ping.
   *
   * @param server the server
   * @param loop the event loop for a new connection to the server
   * @param options the version and virtual host to ping with
   * @return the answer. It fails if the server didn't answer or already got too many pings.
   */
  public CompletableFuture<ServerPing> ping(VelocityRegisteredServer server,
      @Nullable EventLoop loop, PingOptions options) {
    Key key = new Key(server.getServerInfo(), options.getProtocolVersion(),
        options.getVirtualHost());
    CompletableFuture<Optional<ServerPing>> answer = this.answers.getIfPresent(key);
    if (answer == null) {
      // Refused pings are not cached, so a flood of different virtual hosts doesn't use memory
      if (!allowsPing(key.server())) {
        return CompletableFuture.failedFuture(NO_ANSWER);
      }
      // The cache would drop failed pings, and then every request would ping an offline server
      answer = this.answers.get(key, (ignored, executor) -> server.ping(loop, options)
          .handle((ping, error) -> Optional.ofNullable(ping)));
    }
    return answer.thenApply(ping -> ping.orElseThrow(() -> NO_ANSWER));
  }

  private boolean allowsPing(ServerInfo server) {
    long second = TimeUnit.NANOSECONDS.toSeconds(this.ticker.read());
    Window window = this.windows.asMap().compute(server, (key, current) ->
        current == null || current.second() != second
            ? new Window(second, 1) : new Window(second, current.pings() + 1));
    return window.pings() <= this.maxPingsPerSecond.getAsInt();
  }

  private record Key(ServerInfo server, ProtocolVersion version, @Nullable String virtualHost) {
  }

  private record Window(long second, int pings) {
  }
}
