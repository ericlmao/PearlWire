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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent.Status;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.connection.client.ClientConfigSessionHandler;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ResourcePackHandler;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.protocol.packet.RemoveResourcePackPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackRequestPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackResponsePacket;
import com.velocitypowered.proxy.protocol.packet.TransferPacket;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import com.velocitypowered.proxy.testutil.FakePluginManager;
import com.velocitypowered.proxy.util.VelocityChannelRegistrar;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
  private final FakePluginManager pluginManager = new FakePluginManager();
  private final VelocityEventManager eventManager = new VelocityEventManager(pluginManager);
  private VelocityServer server;
  private ConnectedPlayer player;
  private ResourcePackHandler packs;
  private MinecraftSessionHandler clientHandler;

  @BeforeEach
  void setUp() {
    server = mock(VelocityServer.class);
    when(server.getEventManager()).thenReturn(eventManager);
    when(server.getConfiguration()).thenReturn(mock(VelocityConfiguration.class));
    when(server.getObfuscatedPackRegistry()).thenReturn(new ObfuscatedPackRegistry());
    when(server.getChannelRegistrar()).thenReturn(new VelocityChannelRegistrar());
    PearlWireConfiguration configuration = mock(PearlWireConfiguration.class);
    when(configuration.resourcePacks())
        .thenReturn(new PearlWireConfiguration.ResourcePacks(true, true));
    when(server.getPearlWireConfiguration()).thenReturn(configuration);
    PackHashMessageHandler messageHandler = new PackHashMessageHandler(server);
    messageHandler.onConfigurationLoad();
    when(server.getPackHashMessageHandler()).thenReturn(messageHandler);

    MinecraftConnection client = connection(sentToClient);
    when(client.getActiveSessionHandler()).thenReturn(mock(ClientPlaySessionHandler.class));
    when(client.getState()).thenReturn(StateRegistry.PLAY);

    player = mock(ConnectedPlayer.class);
    when(player.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_1_20_3);
    when(player.getConnection()).thenReturn(client);
    packs = ResourcePackHandler.create(player, server);
    when(player.resourcePackHandler()).thenReturn(packs);
    clientHandler = new ClientPlaySessionHandler(server, player);
    when(serverConnection.getPlayer()).thenReturn(player);
    MinecraftConnection backend = connection(sentToServer);
    when(serverConnection.getConnection()).thenReturn(backend);
    when(serverConnection.ensureConnected()).thenReturn(backend);
    when(serverConnection.getPhase()).thenReturn(mock(BackendConnectionPhase.class));
    when(serverConnection.getServerInfo())
        .thenReturn(new ServerInfo("survival", new InetSocketAddress("localhost", 25565)));
    VelocityRegisteredServer registeredServer = mock(VelocityRegisteredServer.class);
    when(registeredServer.getPlayersConnected()).thenReturn(List.of(player));
    when(serverConnection.getServer()).thenReturn(registeredServer);
  }

  @AfterEach
  void tearDown() {
    channel.finishAndReleaseAll();
    pluginManager.shutdown();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void keepsObfuscatedPackOnServerSwitch(boolean configuration) throws InterruptedException {
    // Plugins can use the announcements too
    CountDownLatch announcements = new CountDownLatch(2);
    eventManager.register(FakePluginManager.PLUGIN_A, PluginMessageEvent.class, (short) 0, event -> {
      event.setResult(PluginMessageEvent.ForwardResult.handled());
      announcements.countDown();
    });
    if (configuration) {
      clientHandler = new ClientConfigSessionHandler(server, player);
    }
    load(OLD_ID, OLD_HASH);

    MinecraftSessionHandler handler = configuration
        ? new ConfigSessionHandler(server, serverConnection, new CompletableFuture<>())
        : new BackendPlaySessionHandler(server, serverConnection);
    announce(handler, OLD_HASH);
    announce(handler, NEW_HASH);
    handler.handle(new RemoveResourcePackPacket());
    handler.handle(request(NEW_ID, NEW_HASH));
    channel.runPendingTasks();

    assertEquals(List.of(), sentToClient);
    // The plugin gets them on another thread
    assertTrue(announcements.await(5, TimeUnit.SECONDS));
    assertEquals(List.of(Status.ACCEPTED, Status.DOWNLOADED, Status.SUCCESSFUL),
        sentToServer.stream().map(packet -> ((ResourcePackResponsePacket) packet).getStatus())
            .toList());
    assertTrue(sentToServer.stream()
        .allMatch(packet -> ((ResourcePackResponsePacket) packet).getId().equals(NEW_ID)));

    // The client still uses the old ID for the pack, but the server may use it for another one
    handler.handle(request(OLD_ID, "d".repeat(40)));
    channel.runPendingTasks();
    UUID clientId = ((ResourcePackRequestPacket) sentToClient.getFirst()).getId();
    assertNotEquals(OLD_ID, clientId);
    ResourcePackResponsePacket response =
        new ResourcePackResponsePacket(clientId, "", Status.SUCCESSFUL);
    assertFalse(clientHandler.handle(response));
    assertEquals(OLD_ID, response.getId());
    assertTrue(packs.remove(OLD_ID));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void removesPacksBeforeTransfer(boolean configuration) {
    load(OLD_ID, OLD_HASH);
    MinecraftSessionHandler handler = configuration
        ? new ConfigSessionHandler(server, serverConnection, new CompletableFuture<>())
        : new BackendPlaySessionHandler(server, serverConnection);
    handler.handle(new RemoveResourcePackPacket());
    handler.handle(new TransferPacket("localhost", 25565));
    channel.runPendingTasks();

    assertEquals(List.of(RemoveResourcePackPacket.class, TransferPacket.class),
        sentToClient.stream().map(Object::getClass).toList());
  }

  @Test
  void preparesPacksWhenPlayerHasJoined() {
    load(OLD_ID, OLD_HASH);
    BackendPlaySessionHandler handler = new BackendPlaySessionHandler(server, serverConnection);
    handler.handle(new RemoveResourcePackPacket());
    channel.runPendingTasks();
    channel.advanceTimeBy(2, TimeUnit.SECONDS);

    handler.handle(new PluginMessagePacket("minecraft:register",
        Unpooled.copiedBuffer("nexo:proxy_handshake", StandardCharsets.UTF_8)));
    handler.activated();
    verify(serverConnection).sendPluginMessage(
        MinecraftChannelIdentifier.create("nexo", "proxy_handshake"), new byte[0]);
    channel.advanceTimeBy(2, TimeUnit.SECONDS);
    channel.runPendingTasks();
    assertEquals(List.of(), sentToClient);

    channel.advanceTimeBy(1, TimeUnit.SECONDS);
    channel.runPendingTasks();
    assertEquals(OLD_ID, ((RemoveResourcePackPacket) sentToClient.getFirst()).getId());
  }

  private void load(UUID id, String hash) {
    packs.queueResourcePack(request(id, hash).toServerPromptedPack());
    clientHandler.handle(new ResourcePackResponsePacket(id, "", Status.SUCCESSFUL));
    sentToClient.clear();
  }

  private void announce(MinecraftSessionHandler handler, String hash) {
    String message = "{\"obfuscated\": \"" + hash + "\", \"unobfuscated\": \"" + ORIGINAL_HASH
        + "\"}";
    PluginMessagePacket packet = new PluginMessagePacket("nexo:pack_hash",
        Unpooled.copiedBuffer(message, StandardCharsets.UTF_8));
    handler.handle(packet);
    channel.runPendingTasks();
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
