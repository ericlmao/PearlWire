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

package org.pearlwire.proxy.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.protocol.StateRegistry;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import net.kyori.adventure.text.Component;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.pearlwire.proxy.config.QueueConfiguration;
import org.pearlwire.proxy.config.ShutdownTransferConfiguration;

class ShutdownTransferTest {

  private static final InetSocketAddress SELF = address("self");
  private static final InetSocketAddress FIRST = address("first");
  private static final InetSocketAddress SECOND = address("second");
  private static final Component REASON = Component.text("Restarting");
  private static final long WAIT = 2000;

  private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
  private final VelocityServer server = mock(VelocityServer.class, RETURNS_DEEP_STUBS);
  private final ProxyRegistry registry = mock(ProxyRegistry.class);
  private final List<InetSocketAddress> destinations = new ArrayList<>();
  private ShutdownTransfer transfer;

  private static InetSocketAddress address(String host) {
    return InetSocketAddress.createUnresolved(host, 25565);
  }

  @BeforeEach
  void setUp() {
    when(this.server.getPlayerCount()).thenReturn(7);
    when(this.server.getConfiguration().isAcceptTransfers()).thenReturn(true);
    this.transfer = new ShutdownTransfer(this.server, this.worker, redis -> this.registry,
        Duration.ofMillis(200));
  }

  @AfterEach
  void tearDown() {
    this.worker.shutdownNow();
  }

  private void configure(boolean enabled, @Nullable InetSocketAddress address, boolean redis) {
    when(this.server.getPearlWireConfiguration().shutdownTransfer())
        .thenReturn(new ShutdownTransferConfiguration(enabled, address));
    when(this.server.getPearlWireConfiguration().queue().redis())
        .thenReturn(new QueueConfiguration.Redis(redis, "localhost", 6379, "", "", 0, false, "a"));
    this.transfer.reload();
  }

  private ConnectedPlayer player(ProtocolVersion version, StateRegistry state,
      boolean isAllowed, boolean leaves) {
    ConnectedPlayer player = mock(ConnectedPlayer.class, RETURNS_DEEP_STUBS);
    CompletableFuture<Void> teardown = new CompletableFuture<>();
    when(player.getProtocolVersion()).thenReturn(version);
    when(player.getConnection().getState()).thenReturn(state);
    when(player.getTeardownFuture()).thenReturn(teardown);
    when(player.transfer(any())).thenAnswer(call -> {
      this.destinations.add(call.getArgument(0));
      if (leaves) {
        teardown.complete(null);
      }
      return CompletableFuture.completedFuture(isAllowed);
    });
    doAnswer(call -> teardown.complete(null)).when(player).disconnect(any());
    return player;
  }

  private ConnectedPlayer player() {
    return player(ProtocolVersion.MINECRAFT_1_20_5, StateRegistry.PLAY, true, true);
  }

  private void setOthers(ProxyInfo... others) {
    when(this.registry.findOthers()).thenReturn(List.of(others));
  }

  @Test
  void announcesItselfUntilItCloses() {
    configure(true, SELF, true);
    verify(this.registry, timeout(WAIT)).announce(new ProxyInfo(SELF, 7));

    this.transfer.close();
    this.transfer.evacuate(List.of(), REASON);
    verify(this.registry, timeout(WAIT)).close();
    // Plugins can still close the listeners
    this.transfer.close();
    InOrder order = inOrder(this.registry);
    order.verify(this.registry).announce(any());
    order.verify(this.registry).withdraw();
    order.verify(this.registry).close();
    order.verifyNoMoreInteractions();
  }

  @Test
  void doesNotAnnounceItselfIfItCanNotReceivePlayers() {
    configure(true, null, true);
    this.transfer.evacuate(List.of(player()), REASON);
    verify(this.registry, never()).announce(any());
  }

  @Test
  void doesNotAnnounceItselfIfItRejectsTransfers() {
    when(this.server.getConfiguration().isAcceptTransfers()).thenReturn(false);
    configure(true, SELF, true);
    this.transfer.evacuate(List.of(player()), REASON);
    verify(this.registry, never()).announce(any());
  }

  @Test
  void withdrawsWhenItIsTurnedOff() {
    configure(true, SELF, true);
    verify(this.registry, timeout(WAIT)).announce(any());

    configure(false, SELF, true);
    verify(this.registry, timeout(WAIT)).close();
    verify(this.registry).withdraw();
  }

  @Test
  void spreadsPlayersOverProxies() {
    setOthers(new ProxyInfo(FIRST, 3), new ProxyInfo(SECOND, 1));
    configure(true, SELF, true);
    List<ConnectedPlayer> players = List.of(player(), player(), player(), player());
    this.transfer.evacuate(players, REASON);

    assertEquals(List.of(SECOND, SECOND, FIRST, SECOND), this.destinations);
    for (ConnectedPlayer player : players) {
      verify(player, never()).disconnect(any());
    }
  }

  @Test
  void disconnectsPlayersWhoCanNotBeTransferred() {
    setOthers(new ProxyInfo(FIRST, 0));
    configure(true, SELF, true);
    ConnectedPlayer old =
        player(ProtocolVersion.MINECRAFT_1_20_3, StateRegistry.PLAY, true, true);
    ConnectedPlayer loggingIn =
        player(ProtocolVersion.MINECRAFT_1_20_5, StateRegistry.LOGIN, true, true);
    ConnectedPlayer configuring =
        player(ProtocolVersion.MINECRAFT_1_21, StateRegistry.CONFIG, true, true);
    this.transfer.evacuate(List.of(old, loggingIn, configuring), REASON);

    verify(old).disconnect(REASON);
    verify(loggingIn).disconnect(REASON);
    verify(configuring, never()).disconnect(any());
    assertEquals(List.of(FIRST), this.destinations);
  }

  @Test
  void disconnectsPlayersWhoDoNotLeave() {
    setOthers(new ProxyInfo(FIRST, 0));
    configure(true, SELF, true);
    ConnectedPlayer denied =
        player(ProtocolVersion.MINECRAFT_1_21, StateRegistry.PLAY, false, false);
    ConnectedPlayer stuck =
        player(ProtocolVersion.MINECRAFT_1_21, StateRegistry.PLAY, true, false);
    this.transfer.evacuate(List.of(denied, stuck), REASON);

    verify(denied).disconnect(REASON);
    verify(stuck).disconnect(REASON);
  }

  @Test
  void disconnectsEveryoneWithoutOtherProxies() {
    setOthers();
    configure(true, SELF, true);
    ConnectedPlayer player = player();
    this.transfer.evacuate(List.of(player), REASON);

    verify(player).disconnect(REASON);
    assertTrue(this.destinations.isEmpty());
  }

  @Test
  void disconnectsEveryoneIfRedisFails() {
    doThrow(new IllegalStateException("Redis is down")).when(this.registry).announce(any());
    when(this.registry.findOthers()).thenThrow(new IllegalStateException("Redis is down"));
    configure(true, SELF, true);
    ConnectedPlayer player = player();
    this.transfer.evacuate(List.of(player), REASON);

    verify(player).disconnect(REASON);
  }

  @Test
  void doesNotUseRedisIfItIsOff() {
    configure(false, SELF, true);
    configure(true, SELF, false);
    ConnectedPlayer player = player();
    this.transfer.evacuate(List.of(player), REASON);

    verify(player).disconnect(REASON);
    verifyNoInteractions(this.registry);
  }
}
