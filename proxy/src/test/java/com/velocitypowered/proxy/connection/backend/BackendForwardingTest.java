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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.ConnectionRequestBuilder.Status;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.proxy.CrumpleTestSupport;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.PlayerInfoForwarding;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.ConnectionTypes;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.PlayerDataForwarding;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.util.ConnectionRequestResults.Impl;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.network.BackendChannelInitializer;
import com.velocitypowered.proxy.protocol.packet.LoginPluginMessagePacket;
import com.velocitypowered.proxy.protocol.packet.LoginPluginResponsePacket;
import com.velocitypowered.proxy.protocol.packet.ServerLoginSuccessPacket;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioSocketChannel;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.pearlwire.proxy.config.PearlWireConfiguration;
import org.pearlwire.proxy.config.ServerConnectionsConfiguration;

class BackendForwardingTest {

  private static final String SECRET = "forwarding-secret";

  private final EventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
  private final VelocityServer server = mock(VelocityServer.class);
  private final VelocityConfiguration configuration = mock(VelocityConfiguration.class);
  private final PearlWireConfiguration pearlWireConfiguration = mock(PearlWireConfiguration.class);
  private final ConnectedPlayer player = mock(ConnectedPlayer.class);
  private final MinecraftConnection client = mock(MinecraftConnection.class);
  private final GameProfile profile = GameProfile.forOfflinePlayer("Player");

  @BeforeAll
  static void setUpCrumple() {
    CrumpleTestSupport.load();
  }

  @BeforeEach
  void setUp() {
    when(server.getConfiguration()).thenReturn(configuration);
    when(server.getPearlWireConfiguration()).thenReturn(pearlWireConfiguration);
    when(server.getEventManager()).thenReturn(mock(VelocityEventManager.class));
    when(server.getBackendChannelInitializer()).thenReturn(new BackendChannelInitializer(server));
    when(server.createBootstrap(any()))
        .thenReturn(new Bootstrap().group(group).channel(NioSocketChannel.class));
    when(configuration.getReadTimeout()).thenReturn(10_000);
    when(configuration.getForwardingSecret())
        .thenReturn(SECRET.getBytes(StandardCharsets.UTF_8));

    when(client.getType()).thenReturn(ConnectionTypes.VANILLA);
    when(player.getConnection()).thenReturn(client);
    when(player.getGameProfile()).thenReturn(profile);
    when(player.getUsername()).thenReturn(profile.getName());
    when(player.getUniqueId()).thenReturn(profile.getId());
    when(player.getVirtualHost()).thenReturn(Optional.empty());
    when(player.getRemoteAddress()).thenReturn(new InetSocketAddress("203.0.113.7", 1234));
    setVersion(ProtocolVersion.MINECRAFT_1_21_4);
  }

  @AfterEach
  void tearDown() {
    group.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
  }

  @ParameterizedTest
  @EnumSource(PlayerInfoForwarding.class)
  void sendsDataOfModeInHandshake(PlayerInfoForwarding mode) throws Exception {
    // The mode in velocity.toml has to be irrelevant
    configure(mode == PlayerInfoForwarding.LEGACY
        ? PlayerInfoForwarding.MODERN : PlayerInfoForwarding.LEGACY, mode);

    String handshake;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      connection(socket.getLocalPort()).connect();
      socket.setSoTimeout(5000);
      try (Socket connection = socket.accept()) {
        connection.setSoTimeout(5000);
        InputStream stream = connection.getInputStream();
        int length = stream.read();
        if (length >= 128) {
          length += (stream.read() - 1) * 128;
        }
        handshake = new String(stream.readNBytes(length), StandardCharsets.UTF_8);
      }
    }

    boolean legacy = mode == PlayerInfoForwarding.LEGACY;
    boolean bungeeGuard = mode == PlayerInfoForwarding.BUNGEEGUARD;
    assertEquals(legacy || bungeeGuard,
        handshake.contains("\0" + "203.0.113.7\0" + profile.getUndashedId()));
    assertEquals(bungeeGuard, handshake.contains(SECRET));
  }

  @Test
  void rejectsOldClientForModernServer() {
    configure(PlayerInfoForwarding.LEGACY, PlayerInfoForwarding.MODERN);
    setVersion(ProtocolVersion.MINECRAFT_1_12_2);

    Impl result = connection(1).connect().join();

    assertEquals(Status.SERVER_DISCONNECTED, result.getStatus());
    assertTrue(result.isSafe());
  }

  @Test
  void answersModernServer() {
    configure(PlayerInfoForwarding.NONE, PlayerInfoForwarding.MODERN);

    assertTrue(requestForwarding(PlayerInfoForwarding.MODERN).isSuccess());
  }

  @Test
  void doesNotAnswerServerWithOtherMode() {
    assertFalse(requestForwarding(PlayerInfoForwarding.LEGACY).isSuccess());
  }

  @Test
  void rejectsModernServerThatDoesNotAskForData() {
    VelocityServerConnection connection = mock(VelocityServerConnection.class);
    when(connection.getForwardingMode()).thenReturn(PlayerInfoForwarding.MODERN);
    when(connection.getServer()).thenReturn(mock(VelocityRegisteredServer.class));
    CompletableFuture<Impl> result = new CompletableFuture<>();

    new LoginSessionHandler(server, connection, result).handle(new ServerLoginSuccessPacket());

    assertFalse(result.join().isSuccessful());
  }

  @Test
  void keepsModeWhenConfigurationChanges() {
    configure(PlayerInfoForwarding.LEGACY, PlayerInfoForwarding.MODERN);
    VelocityServerConnection connection = connection(1);
    configure(PlayerInfoForwarding.LEGACY, PlayerInfoForwarding.NONE);

    assertEquals(PlayerInfoForwarding.MODERN, connection.getForwardingMode());
  }

  private LoginPluginResponsePacket requestForwarding(PlayerInfoForwarding mode) {
    List<Object> sent = new ArrayList<>();
    MinecraftConnection backend = mock(MinecraftConnection.class);
    when(backend.write(any())).thenAnswer(call -> {
      sent.add(call.getArgument(0));
      return null;
    });
    VelocityServerConnection connection = mock(VelocityServerConnection.class);
    when(connection.getForwardingMode()).thenReturn(mode);
    when(connection.ensureConnected()).thenReturn(backend);
    when(connection.getPlayer()).thenReturn(player);
    when(connection.getPlayerRemoteAddressAsString()).thenReturn("203.0.113.7");

    new LoginSessionHandler(server, connection, new CompletableFuture<>()).handle(
        new LoginPluginMessagePacket(1, PlayerDataForwarding.CHANNEL, Unpooled.EMPTY_BUFFER));
    return (LoginPluginResponsePacket) sent.getFirst();
  }

  private void setVersion(ProtocolVersion version) {
    when(client.getProtocolVersion()).thenReturn(version);
    when(player.getProtocolVersion()).thenReturn(version);
  }

  private void configure(PlayerInfoForwarding mode, PlayerInfoForwarding lobbyMode) {
    when(configuration.getPlayerInfoForwardingMode()).thenReturn(mode);
    when(pearlWireConfiguration.serverConnections()).thenReturn(
        new ServerConnectionsConfiguration(Duration.ofSeconds(6), Map.of("lobby", lobbyMode)));
  }

  private VelocityServerConnection connection(int port) {
    InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    VelocityRegisteredServer lobby =
        new VelocityRegisteredServer(server, new ServerInfo("lobby", address));
    return new VelocityServerConnection(lobby, null, player, server);
  }
}
