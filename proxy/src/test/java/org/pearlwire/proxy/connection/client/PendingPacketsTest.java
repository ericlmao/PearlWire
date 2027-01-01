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

package org.pearlwire.proxy.connection.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.backend.BackendConnectionPhases;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ClientConfigSessionHandler;
import com.velocitypowered.proxy.connection.client.ClientConnectionPhases;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.protocol.MinecraftPacket;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.protocol.packet.chat.ChatAcknowledgementPacket;
import com.velocitypowered.proxy.protocol.packet.chat.ChatQueue;
import com.velocitypowered.proxy.util.VelocityChannelRegistrar;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pearlwire.proxy.config.FloodLimitsConfiguration;
import org.pearlwire.proxy.config.PearlWireConfiguration;

class PendingPacketsTest {

  private static final MinecraftChannelIdentifier CHANNEL =
      MinecraftChannelIdentifier.create("test", "channel");

  private final EmbeddedChannel channel = new EmbeddedChannel();
  private final VelocityServer server = mock(VelocityServer.class);
  private final ConnectedPlayer player = mock(ConnectedPlayer.class);
  private final MinecraftConnection backend = mock(MinecraftConnection.class);
  private final List<Object> written = new ArrayList<>();
  private final List<CompletableFuture<PluginMessageEvent>> events = new ArrayList<>();

  @BeforeEach
  void setUp() {
    PearlWireConfiguration configuration = mock(PearlWireConfiguration.class);
    when(configuration.floodLimits()).thenReturn(new FloodLimitsConfiguration(3, 1, 3, 1));
    when(this.server.getPearlWireConfiguration()).thenReturn(configuration);

    when(this.backend.eventLoop()).thenReturn(this.channel.eventLoop());
    when(this.backend.getState()).thenReturn(StateRegistry.PLAY);
    doAnswer(call -> this.written.add(call.getArgument(0))).when(this.backend).write(any());
    VelocityServerConnection connection = mock(VelocityServerConnection.class);
    when(connection.getConnection()).thenReturn(this.backend);
    when(connection.ensureConnected()).thenReturn(this.backend);
    when(connection.getPhase()).thenReturn(BackendConnectionPhases.VANILLA);
    when(connection.getPlayer()).thenReturn(this.player);

    MinecraftConnection client = mock(MinecraftConnection.class);
    when(client.eventLoop()).thenReturn(this.channel.eventLoop());
    when(this.player.getConnection()).thenReturn(client);
    when(this.player.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_1_21_4);
    when(this.player.getPhase()).thenReturn(ClientConnectionPhases.VANILLA);
    when(this.player.ensureAndGetCurrentServer()).thenReturn(connection);
    when(this.player.getConnectedServer()).thenReturn(connection);
    when(this.player.getConnectionInFlight()).thenReturn(connection);
    PendingPackets pluginMessages = PendingPackets.ofPluginMessages(this.server, this.player);
    when(this.player.getPendingPluginMessages()).thenReturn(pluginMessages);

    VelocityChannelRegistrar registrar = new VelocityChannelRegistrar();
    registrar.register(CHANNEL);
    when(this.server.getChannelRegistrar()).thenReturn(registrar);
    VelocityEventManager eventManager = mock(VelocityEventManager.class);
    when(eventManager.fire(any(PluginMessageEvent.class))).thenAnswer(call -> {
      CompletableFuture<PluginMessageEvent> event = new CompletableFuture<>();
      this.events.add(event);
      return event;
    });
    when(this.server.getEventManager()).thenReturn(eventManager);
  }

  @AfterEach
  void tearDown() {
    this.channel.finishAndReleaseAll();
  }

  @Test
  void limitsCount() {
    PendingPackets packets = PendingPackets.ofPluginMessages(this.server, this.player);
    for (int i = 0; i < 3; i++) {
      assertTrue(packets.reserve(1));
    }
    verifyDisconnects(0);

    assertFalse(packets.reserve(1));
    packets.release(1);
    assertFalse(packets.reserve(1));
    verifyDisconnects(1);
  }

  @Test
  void limitsSize() {
    PendingPackets packets = PendingPackets.ofPluginMessages(this.server, this.player);
    assertTrue(packets.reserve(1024));
    packets.release(1024);
    assertTrue(packets.reserve(1024));
    assertFalse(packets.reserve(1));
  }

  @Test
  void limitsPluginMessagesInPlay() {
    ClientPlaySessionHandler handler = new ClientPlaySessionHandler(this.server, this.player);
    for (int i = 0; i < 3; i++) {
      handler.handle(pluginMessage());
    }
    verifyDisconnects(0);

    handler.handle(pluginMessage());
    verifyDisconnects(1);
    assertEquals(3, this.events.size());
  }

  @Test
  void limitsPluginMessagesInConfiguration() {
    ClientConfigSessionHandler handler = new ClientConfigSessionHandler(this.server, this.player);
    for (int i = 0; i < 4; i++) {
      handler.handle(pluginMessage());
    }

    verifyDisconnects(1);
    assertEquals(3, this.events.size());
  }

  @Test
  void handledPluginMessagesDoNotCount() {
    ClientPlaySessionHandler handler = new ClientPlaySessionHandler(this.server, this.player);
    for (int i = 0; i < 10; i++) {
      handler.handle(pluginMessage());
      if (i % 2 == 0) {
        this.events.getLast().completeExceptionally(new IllegalStateException("broken plugin"));
      } else {
        this.events.getLast().complete(new PluginMessageEvent(this.player,
            this.player.getConnectedServer(), CHANNEL, new byte[0]));
      }
      this.channel.runPendingTasks();
    }

    verifyDisconnects(0);
    assertEquals(5, this.written.size());
  }

  @Test
  void limitsChatPackets() {
    ChatQueue queue = chatQueue();
    queue.queuePacket(lastSeen -> new CompletableFuture<>(), null, null);
    queue.handleAcknowledgement(1);
    queue.handleAcknowledgement(1);
    verifyDisconnects(0);

    queue.handleAcknowledgement(1);
    queue.handleAcknowledgement(1);
    verifyDisconnects(1);
  }

  @Test
  void packetsFromProxyDoNotCount() {
    ChatQueue queue = chatQueue();
    CompletableFuture<MinecraftPacket> first = new CompletableFuture<>();
    queue.queuePacket(lastSeen -> first, null, null);
    for (int i = 0; i < 10; i++) {
      queue.queuePacket(state -> new ChatAcknowledgementPacket(1));
    }
    verifyDisconnects(0);

    first.complete(null);
    for (int i = 0; i < 10; i++) {
      this.channel.runPendingTasks();
    }
    assertEquals(10, this.written.size());
  }

  @Test
  void handledChatPacketsDoNotCount() {
    ChatQueue queue = chatQueue();
    for (int i = 0; i < 10; i++) {
      queue.queuePacket(lastSeen -> completed(new ChatAcknowledgementPacket(1)), null, null);
      this.channel.runPendingTasks();
    }

    verifyDisconnects(0);
    assertEquals(10, this.written.size());
  }

  private static CompletableFuture<MinecraftPacket> completed(MinecraftPacket packet) {
    return CompletableFuture.completedFuture(packet);
  }

  private ChatQueue chatQueue() {
    return new ChatQueue(this.player, PendingPackets.ofChat(this.server, this.player));
  }

  private static PluginMessagePacket pluginMessage() {
    return new PluginMessagePacket(CHANNEL.getId(), Unpooled.wrappedBuffer(new byte[10]));
  }

  private void verifyDisconnects(int count) {
    verify(this.player, count == 0 ? never() : times(count)).disconnect(any(Component.class));
  }
}
