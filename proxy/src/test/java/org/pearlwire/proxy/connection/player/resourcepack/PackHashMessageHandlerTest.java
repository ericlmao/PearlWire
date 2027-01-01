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

package org.pearlwire.proxy.connection.player.resourcepack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import com.velocitypowered.proxy.util.VelocityChannelRegistrar;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.pearlwire.proxy.config.PearlWireConfiguration;

class PackHashMessageHandlerTest {

  private static final String CHANNEL = "nexo:pack_hash";
  private static final String FIRST = "a".repeat(40);
  private static final String SECOND = "b".repeat(40);
  private static final String ORIGINAL = "c".repeat(40);

  private final ObfuscatedPackRegistry registry = new ObfuscatedPackRegistry();
  private final VelocityChannelRegistrar channels = new VelocityChannelRegistrar();
  private final VelocityServer server = mock(VelocityServer.class);
  private final VelocityServerConnection connection = mock(VelocityServerConnection.class);
  private final VelocityRegisteredServer registeredServer = mock(VelocityRegisteredServer.class);
  private final MinecraftConnection backend = mock(MinecraftConnection.class);
  private final PackHashMessageHandler handler = new PackHashMessageHandler(server);

  @BeforeEach
  void setUp() {
    when(server.getObfuscatedPackRegistry()).thenReturn(registry);
    when(server.getChannelRegistrar()).thenReturn(channels);
    when(connection.getServer()).thenReturn(registeredServer);
    when(connection.getServerInfo())
        .thenReturn(new ServerInfo("survival", new InetSocketAddress("localhost", 25565)));
    when(connection.ensureConnected()).thenReturn(backend);
    when(backend.getState()).thenReturn(StateRegistry.PLAY);
    configure(true, true);
  }

  @Test
  void learnsHashesOfObfuscatedPacks() {
    assertFalse(isSameContent(FIRST, SECOND));

    process(CHANNEL, announcement(FIRST, ORIGINAL));
    process(CHANNEL, announcement(SECOND.toUpperCase(), ORIGINAL));

    assertTrue(isSameContent(FIRST, SECOND));
    assertTrue(isSameContent(FIRST, ORIGINAL));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "", "null", "[]", "{", "not json", "{}", "{\"obfuscated\": 1, \"unobfuscated\": []}",
      "{\"obfuscated\": \"../../etc\", \"unobfuscated\": \"x\"}",
      "{\"obfuscated\": \"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\", \"unobfuscated\": \"\"}",
      "{\"obfuscated\": \"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}"
  })
  void ignoresMessagesWithoutBothHashes(String message) {
    process(CHANNEL, message);
    assertFalse(isSameContent(FIRST, ORIGINAL));
    assertFalse(isSameContent(FIRST, SECOND));
  }

  @Test
  void leavesOtherChannelsAlone() {
    process("minecraft:brand", announcement(FIRST, ORIGINAL));
    assertFalse(isSameContent(FIRST, ORIGINAL));
  }

  @Test
  void doesNothingWhenDisabled() {
    when(registeredServer.getPlayersConnected()).thenReturn(List.of(mock(Player.class)));
    listen();
    for (boolean blockDuplicates : new boolean[] {true, false}) {
      configure(blockDuplicates, !blockDuplicates);

      handler.onConfigurationLoad();
      handler.onServerJoin(connection);
      process(CHANNEL, announcement(FIRST, ORIGINAL));
    }

    assertTrue(channels.getModernChannelIds().isEmpty());
    assertFalse(isSameContent(FIRST, ORIGINAL));
    verify(connection, never()).sendPluginMessage(any(), any(byte[].class));
  }

  @Test
  void registersChannel() {
    handler.onConfigurationLoad();
    handler.onConfigurationLoad();
    assertEquals(1, channels.getModernChannelIds().size());
    assertEquals(PackHashMessageHandler.PACK_HASH_CHANNEL, channels.getFromId(CHANNEL));
  }

  @Test
  void greetsServerWhenFirstPlayerJoins() {
    listen();
    joinWithPlayers(1);
    joinWithPlayers(2);
    verifyGreetings(1);

    // The server may have restarted while nobody was on it
    joinWithPlayers(1);
    verifyGreetings(2);
  }

  @Test
  void greetsServerWithPlayersAfterItWasEnabled() {
    listen();
    joinWithPlayers(1);
    configure(true, false);
    handler.onConfigurationLoad();
    configure(true, true);
    handler.onConfigurationLoad();

    joinWithPlayers(2);
    joinWithPlayers(3);
    verifyGreetings(2);
  }

  @Test
  void onlyGreetsServersThatListen() {
    when(registeredServer.getPlayersConnected()).thenReturn(List.of(mock(Player.class)));
    process("minecraft:register", "other:channel\0nexo:proxy_handshake_2");
    handler.onServerJoin(connection);
    verifyGreetings(0);

    process("minecraft:register", "other:channel\0nexo:proxy_handshake");
    verifyGreetings(1);
  }

  @Test
  void greetsServerThatRegistersDuringConfigurationAfterJoin() {
    when(backend.getState()).thenReturn(StateRegistry.CONFIG);
    process("minecraft:register", "nexo:proxy_handshake");
    verifyGreetings(0);

    joinWithPlayers(2);
    verifyGreetings(1);
  }

  private void listen() {
    when(backend.getState()).thenReturn(StateRegistry.CONFIG);
    process("minecraft:register", "nexo:proxy_handshake");
    when(backend.getState()).thenReturn(StateRegistry.PLAY);
  }

  private void joinWithPlayers(int players) {
    when(registeredServer.getPlayersConnected())
        .thenReturn(Collections.nCopies(players, mock(Player.class)));
    handler.onServerJoin(connection);
  }

  private void verifyGreetings(int count) {
    verify(connection, times(count))
        .sendPluginMessage(PackHashMessageHandler.HANDSHAKE_CHANNEL, new byte[0]);
  }

  private void configure(boolean blockDuplicates, boolean matchObfuscated) {
    PearlWireConfiguration configuration = mock(PearlWireConfiguration.class);
    when(configuration.resourcePacks()).thenReturn(
        new PearlWireConfiguration.ResourcePacks(blockDuplicates, matchObfuscated));
    when(server.getPearlWireConfiguration()).thenReturn(configuration);
  }

  private void process(String channel, String message) {
    PluginMessagePacket packet = new PluginMessagePacket(channel,
        Unpooled.copiedBuffer(message, StandardCharsets.UTF_8));
    try {
      handler.process(packet, connection);
    } finally {
      packet.release();
    }
  }

  private boolean isSameContent(String first, String second) {
    return registry.isSameContent(
        ByteBufUtil.decodeHexDump(first), ByteBufUtil.decodeHexDump(second));
  }

  private static String announcement(String obfuscated, String original) {
    return "{\"obfuscated\": \"" + obfuscated + "\", \"unobfuscated\": \"" + original
        + "\", \"templates\": [], \"removesTemplates\": false}";
  }
}
