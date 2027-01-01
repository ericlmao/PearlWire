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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.PingOptions;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

class BackendPingsTest {

  private static final int LIMIT = 5;

  private final List<CompletableFuture<ServerPing>> sent = new ArrayList<>();
  private final VelocityRegisteredServer lobby = server("lobby");
  private final ServerPing answer = new ServerPing(new ServerPing.Version(769, "lobby"), null,
      Component.text("lobby"), null);
  private long nanos;
  private final BackendPings pings = new BackendPings(() -> LIMIT, () -> this.nanos);

  @Test
  void sharesAnswerForOneSecond() {
    CompletableFuture<ServerPing> first = ping("a");
    CompletableFuture<ServerPing> second = ping("a");
    this.sent.getFirst().complete(this.answer);
    assertSame(this.answer, first.join());
    assertSame(this.answer, second.join());

    advance(900);
    assertSame(this.answer, ping("a").join());
    assertEquals(1, this.sent.size());

    advance(200);
    ping("a");
    assertEquals(2, this.sent.size());
  }

  @Test
  void separatesVersionsAndVirtualHosts() {
    ping("a");
    ping("b");
    this.pings.ping(this.lobby, null, PingOptions.builder()
        .version(ProtocolVersion.MINECRAFT_1_8).virtualHost("a").build());

    assertEquals(3, this.sent.size());
  }

  @Test
  void sharesFailureForOneSecond() {
    CompletableFuture<ServerPing> first = ping("a");
    this.sent.getFirst().completeExceptionally(new IOException("offline"));

    assertTrue(first.isCompletedExceptionally());
    assertTrue(ping("a").isCompletedExceptionally());
    assertEquals(1, this.sent.size());
  }

  @Test
  void limitsPingsPerServer() {
    for (int i = 0; i < LIMIT; i++) {
      ping("host-" + i);
    }
    assertTrue(ping("a").isCompletedExceptionally());
    assertEquals(LIMIT, this.sent.size());

    this.pings.ping(server("hub"), null, options("a"));
    assertEquals(LIMIT + 1, this.sent.size());

    advance(1000);
    ping("a");
    assertEquals(LIMIT + 2, this.sent.size());
  }

  private void advance(long millis) {
    this.nanos += Duration.ofMillis(millis).toNanos();
  }

  private CompletableFuture<ServerPing> ping(String virtualHost) {
    return this.pings.ping(this.lobby, null, options(virtualHost));
  }

  private static PingOptions options(String virtualHost) {
    return PingOptions.builder().version(ProtocolVersion.MINECRAFT_1_21_4)
        .virtualHost(virtualHost).build();
  }

  private VelocityRegisteredServer server(String name) {
    VelocityRegisteredServer server = mock(VelocityRegisteredServer.class);
    when(server.getServerInfo())
        .thenReturn(new ServerInfo(name, InetSocketAddress.createUnresolved(name, 25565)));
    when(server.ping(any(), any(PingOptions.class))).thenAnswer(call -> {
      CompletableFuture<ServerPing> ping = new CompletableFuture<>();
      this.sent.add(ping);
      return ping;
    });
    return server;
  }
}
