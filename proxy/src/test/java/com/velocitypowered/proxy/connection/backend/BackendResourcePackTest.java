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

package com.velocitypowered.proxy.connection.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent.Status;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.player.resourcepack.ResourcePackResponseBundle;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ResourcePackHandler;
import com.velocitypowered.proxy.event.MockEventManager;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.protocol.packet.RemoveResourcePackPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackRequestPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackResponsePacket;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.pearlwire.proxy.config.PearlWireConfiguration;
import org.pearlwire.proxy.connection.player.resourcepack.ObfuscatedPackRegistry;
import org.pearlwire.proxy.connection.player.resourcepack.PackHashMessageHandler;

class BackendResourcePackTest {

  private static final UUID OLD_ID = new UUID(0, 1);
  private static final UUID NEW_ID = new UUID(0, 2);
  private static final String OLD_HASH = "a".repeat(40);
  private static final String NEW_HASH = "b".repeat(40);
  private static final String ORIGINAL_HASH = "c".repeat(40);

  private final EmbeddedChannel channel = new EmbeddedChannel();
  private final List<Object> sentToClient = new ArrayList<>();
  private final List<Object> sentToServer = new ArrayList<>();
  private final VelocityServerConnection serverConnection = mock(VelocityServerConnection.class);
  private MockEventManager eventManager;
  private VelocityServer server;
  private ResourcePackHandler packs;

  @BeforeEach
  void setUp() {
    eventManager = new MockEventManager();
    server = mock(VelocityServer.class);
    when(server.getEventManager()).thenReturn(eventManager);
    when(server.getConfiguration()).thenReturn(mock(VelocityConfiguration.class));
    when(server.getObfuscatedPackRegistry()).thenReturn(new ObfuscatedPackRegistry());
    when(server.getPackHashMessageHandler()).thenReturn(new PackHashMessageHandler(server));
    when(server.getPearlWireConfiguration()).thenReturn(
        new PearlWireConfiguration(new PearlWireConfiguration.ResourcePacks(true, true)));

    MinecraftConnection client = connection(sentToClient);
    when(client.getActiveSessionHandler()).thenReturn(mock(ClientPlaySessionHandler.class));

    ConnectedPlayer player = mock(ConnectedPlayer.class);
    when(player.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_1_20_3);
    when(player.getConnection()).thenReturn(client);
    packs = ResourcePackHandler.create(player, server);
    when(player.resourcePackHandler()).thenReturn(packs);
    when(serverConnection.getPlayer()).thenReturn(player);
    MinecraftConnection backend = connection(sentToServer);
    when(serverConnection.getConnection()).thenReturn(backend);
  }

  @AfterEach
  void tearDown() {
    channel.finishAndReleaseAll();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void keepsObfuscatedPackOnServerSwitch(boolean configuration) {
    packs.queueResourcePack(request(OLD_ID, OLD_HASH).toServerPromptedPack());
    packs.onResourcePackResponse(new ResourcePackResponseBundle(OLD_ID, "", Status.SUCCESSFUL));
    sentToClient.clear();

    MinecraftSessionHandler handler = configuration
        ? new ConfigSessionHandler(server, serverConnection, new CompletableFuture<>())
        : new BackendPlaySessionHandler(server, serverConnection);
    announce(handler, OLD_HASH);
    announce(handler, NEW_HASH);
    handler.handle(new RemoveResourcePackPacket());
    handler.handle(request(NEW_ID, NEW_HASH));
    channel.runPendingTasks();

    assertEquals(List.of(), sentToClient);
    assertEquals(List.of(Status.ACCEPTED, Status.DOWNLOADED, Status.SUCCESSFUL),
        sentToServer.stream().map(packet -> ((ResourcePackResponsePacket) packet).getStatus())
            .toList());
    assertTrue(sentToServer.stream()
        .allMatch(packet -> ((ResourcePackResponsePacket) packet).getId().equals(NEW_ID)));
  }

  private void announce(MinecraftSessionHandler handler, String hash) {
    String message = "{\"obfuscated\": \"" + hash + "\", \"unobfuscated\": \"" + ORIGINAL_HASH
        + "\"}";
    PluginMessagePacket packet = new PluginMessagePacket("nexo:pack_hash",
        Unpooled.copiedBuffer(message, StandardCharsets.UTF_8));
    assertTrue(handler.handle(packet));
    packet.release();
  }

  private MinecraftConnection connection(List<Object> packets) {
    MinecraftConnection connection = mock(MinecraftConnection.class);
    when(connection.eventLoop()).thenReturn(channel.eventLoop());
    when(connection.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_1_20_3);
    doAnswer(invocation -> {
      packets.add(invocation.getArgument(0));
      return null;
    }).when(connection).write(any());
    return connection;
  }

  private static ResourcePackRequestPacket request(UUID id, String hash) {
    ResourcePackRequestPacket packet = new ResourcePackRequestPacket();
    packet.setId(id);
    packet.setUrl("https://example.com/" + id);
    packet.setHash(hash);
    return packet;
  }
}
