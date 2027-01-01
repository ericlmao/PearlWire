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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.scheduler.Scheduler;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.scheduler.VelocityScheduler;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pearlwire.proxy.config.PearlWireConfiguration;
import org.pearlwire.proxy.config.ServerNotifierConfiguration;

class ServerNotifierTest {

  private static final ServerNotifierConfiguration SETTINGS = new ServerNotifierConfiguration(true,
      Duration.ofSeconds(5), 2, "<green><server> on", "<red><server> off");

  private final VelocityServer server = mock(VelocityServer.class);
  private final RegisteredServer lobby = mock(RegisteredServer.class);
  private final List<String> messages = new ArrayList<>();
  private final Player staff = player(true);
  private final Player other = player(false);
  private final ServerNotifier notifier = new ServerNotifier(this.server);

  @BeforeEach
  void setUp() {
    when(this.server.getAllPlayers()).thenReturn(List.of(this.other, this.staff));
    when(this.server.getAllServers()).thenReturn(List.of(this.lobby));
    setAddress(1);
    doAnswer(call -> this.messages.add(
        PlainTextComponentSerializer.plainText().serialize(call.getArgument(0))))
        .when(this.staff).sendMessage(any(Component.class));
  }

  @Test
  void tellsPlayersWithPermission() {
    check(true);
    check(false, false);
    assertEquals(List.of("lobby off"), this.messages);

    check(false, false, true, true);
    assertEquals(List.of("lobby off", "lobby on"), this.messages);
    verify(this.other, never()).sendMessage(any(Component.class));
  }

  @Test
  void ignoresSingleFailures() {
    check(true, false, true, false, true);

    assertEquals(List.of(), this.messages);
  }

  @Test
  void ignoresFirstState() {
    check(false, false, false);
    assertEquals(List.of(), this.messages);

    check(true);
    assertEquals(List.of("lobby on"), this.messages);
  }

  @Test
  void doesNotSendEmptyMessages() {
    ServerNotifierConfiguration settings =
        new ServerNotifierConfiguration(true, Duration.ofSeconds(5), 1, "", "off");
    for (boolean online : new boolean[] {true, false, true}) {
      setOnline(online);
      this.notifier.check(settings);
    }

    assertEquals(List.of("off"), this.messages);
  }

  @Test
  void waitsForPreviousPing() {
    when(this.lobby.ping(any())).thenReturn(new CompletableFuture<>());

    this.notifier.check(SETTINGS);
    this.notifier.check(SETTINGS);

    verify(this.lobby, times(1)).ping(any());
  }

  @Test
  void ignoresResultOfRemovedServer() {
    check(true, false);
    CompletableFuture<ServerPing> ping = new CompletableFuture<>();
    when(this.lobby.ping(any())).thenReturn(ping);
    this.notifier.check(SETTINGS);
    when(this.server.getAllServers()).thenReturn(List.of());
    this.notifier.check(SETTINGS);
    ping.completeExceptionally(new IOException("offline"));

    assertEquals(List.of(), this.messages);
  }

  @Test
  void startsOverWhenAddressChanges() {
    check(true);
    setAddress(2);
    check(false, false);

    assertEquals(List.of(), this.messages);
  }

  @Test
  void continuesAfterPlayerFails() {
    check(true);
    when(this.other.hasPermission(any())).thenThrow(new IllegalStateException("broken"))
        .thenReturn(false);
    check(false, false);
    assertEquals(List.of(), this.messages);

    check(true);
    assertEquals(List.of("lobby on"), this.messages);
  }

  @Test
  void appliesConfiguration() {
    ScheduledTask task = mock(ScheduledTask.class);
    Scheduler.TaskBuilder builder = mock(Scheduler.TaskBuilder.class);
    when(builder.repeat(anyLong(), any(TimeUnit.class))).thenReturn(builder);
    when(builder.schedule()).thenReturn(task);
    VelocityScheduler scheduler = mock(VelocityScheduler.class);
    when(scheduler.buildTask(any(), any(Runnable.class))).thenReturn(builder);
    when(this.server.getScheduler()).thenReturn(scheduler);
    configure(SETTINGS);
    this.notifier.reload();
    verify(builder).repeat(eq(5000L), eq(TimeUnit.MILLISECONDS));
    check(true);

    configure(new ServerNotifierConfiguration(false, Duration.ofSeconds(5), 2, "", ""));
    this.notifier.reload();
    verify(task).cancel();
    verify(builder, times(1)).schedule();

    // The state from before it was turned off is outdated
    check(false, false);
    assertEquals(List.of(), this.messages);
  }

  private void configure(ServerNotifierConfiguration settings) {
    PearlWireConfiguration configuration = mock(PearlWireConfiguration.class);
    when(configuration.serverNotifier()).thenReturn(settings);
    when(this.server.getPearlWireConfiguration()).thenReturn(configuration);
  }

  private void check(boolean... results) {
    for (boolean online : results) {
      setOnline(online);
      this.notifier.check(SETTINGS);
    }
  }

  private void setOnline(boolean online) {
    when(this.lobby.ping(any())).thenReturn(online
        ? CompletableFuture.completedFuture(mock(ServerPing.class))
        : CompletableFuture.failedFuture(new IOException("offline")));
  }

  private void setAddress(int port) {
    when(this.lobby.getServerInfo())
        .thenReturn(new ServerInfo("lobby", InetSocketAddress.createUnresolved("localhost", port)));
  }

  private static Player player(boolean permitted) {
    Player player = mock(Player.class);
    when(player.hasPermission(ServerNotifier.PERMISSION)).thenReturn(permitted);
    return player;
  }
}
