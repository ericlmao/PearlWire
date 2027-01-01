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

package com.velocitypowered.proxy.connection.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.event.connection.PreTransferEvent;
import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent.Status;
import com.velocitypowered.api.network.HandshakeIntent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.ConnectionTypes;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.event.MockEventManager;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.protocol.packet.RemoveResourcePackPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackRequestPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackResponsePacket;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pearlwire.proxy.config.PearlWireConfiguration;
import org.pearlwire.proxy.connection.player.resourcepack.ObfuscatedPackRegistry;
import org.pearlwire.proxy.connection.player.resourcepack.ResourcePackDeduplicator;

class ConnectedPlayerResourcePackTest {

  private static final UUID OLD_ID = new UUID(0, 1);
  private static final UUID NEW_ID = new UUID(0, 2);

  private final EmbeddedChannel channel = new EmbeddedChannel();
  private final List<UUID> removedFromClient = new ArrayList<>();
  private VelocityServer server;
  private ConnectedPlayer player;

  @BeforeEach
  void setUp() {
    MockEventManager eventManager = new MockEventManager();
    server = mock(VelocityServer.class);
    when(server.getEventManager()).thenReturn(eventManager);
    when(server.getObfuscatedPackRegistry()).thenReturn(new ObfuscatedPackRegistry());
    PearlWireConfiguration configuration = mock(PearlWireConfiguration.class);
    when(configuration.resourcePacks())
        .thenReturn(new PearlWireConfiguration.ResourcePacks(true, true));
    when(server.getPearlWireConfiguration()).thenReturn(configuration);

    MinecraftConnection connection = mock(MinecraftConnection.class);
    when(connection.getType()).thenReturn(ConnectionTypes.VANILLA);
    when(connection.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_1_20_5);
    when(connection.eventLoop()).thenReturn(channel.eventLoop());
    doAnswer(invocation -> {
      if (invocation.getArgument(0) instanceof RemoveResourcePackPacket packet) {
        removedFromClient.add(packet.getId());
      }
      return null;
    }).when(connection).write(any());
    player = new ConnectedPlayer(server, GameProfile.forOfflinePlayer("Player"), connection, null,
        null, false, HandshakeIntent.LOGIN, null);
    keepPackWithNewId();
  }

  @AfterEach
  void tearDown() {
    channel.finishAndReleaseAll();
  }

  @Test
  void removesPackByIdOfServer() {
    player.removeResourcePacks(OLD_ID, NEW_ID);
    assertEquals(List.of(OLD_ID), removedFromClient);
  }

  @Test
  void removesPackByOnlyId() {
    player.removeResourcePacks(NEW_ID);
    assertEquals(List.of(OLD_ID), removedFromClient);
  }

  @Test
  void clearsPacks() {
    player.clearResourcePacks();
    assertEquals(Arrays.asList((UUID) null), removedFromClient);
  }

  @Test
  void removesPacksBeforeTransfer() {
    player.resourcePackHandler().getDeduplicator().removeForServer(NEW_ID);
    assertEquals(List.of(), removedFromClient);

    player.transferToHost(new InetSocketAddress("localhost", 25565));
    assertEquals(List.of(OLD_ID), removedFromClient);
  }

  @Test
  void tellsIfTransferIsAllowed() {
    InetSocketAddress address = new InetSocketAddress("localhost", 25565);
    assertTrue(player.transfer(address).join());

    VelocityEventManager eventManager = mock(VelocityEventManager.class);
    when(server.getEventManager()).thenReturn(eventManager);
    when(eventManager.fire(any(PreTransferEvent.class))).thenAnswer(call -> {
      PreTransferEvent event = call.getArgument(0);
      event.setResult(PreTransferEvent.TransferResult.denied());
      return CompletableFuture.completedFuture(event);
    });
    assertFalse(player.transfer(address).join());
  }

  /** Lets the client keep a pack of one server that another one sends with a different ID. */
  private void keepPackWithNewId() {
    player.resourcePackHandler().queueResourcePack(request(OLD_ID).toServerPromptedPack());
    new ClientPlaySessionHandler(mock(VelocityServer.class), player)
        .handle(new ResourcePackResponsePacket(OLD_ID, "", Status.SUCCESSFUL));

    ResourcePackDeduplicator deduplicator = player.resourcePackHandler().getDeduplicator();
    player.resourcePackHandler().clearAppliedResourcePacks();
    deduplicator.removeForServer(null);
    deduplicator.keepsPack(request(NEW_ID).toServerPromptedPack(),
        mock(VelocityServerConnection.class));
    assertEquals(List.of(), removedFromClient);
  }

  private static ResourcePackRequestPacket request(UUID id) {
    ResourcePackRequestPacket packet = new ResourcePackRequestPacket();
    packet.setId(id);
    packet.setUrl("https://example.com/" + id);
    packet.setHash("a".repeat(40));
    return packet;
  }
}
