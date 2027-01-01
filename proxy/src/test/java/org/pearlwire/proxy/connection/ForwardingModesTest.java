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

package org.pearlwire.proxy.connection;

import static com.velocitypowered.api.network.ProtocolVersion.MINECRAFT_1_12_2;
import static com.velocitypowered.api.network.ProtocolVersion.MINECRAFT_1_13;
import static com.velocitypowered.proxy.config.PlayerInfoForwarding.BUNGEEGUARD;
import static com.velocitypowered.proxy.config.PlayerInfoForwarding.LEGACY;
import static com.velocitypowered.proxy.config.PlayerInfoForwarding.MODERN;
import static com.velocitypowered.proxy.config.PlayerInfoForwarding.NONE;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.PlayerInfoForwarding;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.ConnectionType;
import com.velocitypowered.proxy.connection.ConnectionTypes;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.pearlwire.proxy.config.PearlWireConfiguration;
import org.pearlwire.proxy.config.ServerConnectionsConfiguration;

class ForwardingModesTest {

  private final VelocityServer server = mock(VelocityServer.class);
  private final VelocityConfiguration configuration = mock(VelocityConfiguration.class);

  @Test
  void usesModeOfServer() {
    configure(MODERN, Map.of("lobby", LEGACY));

    assertEquals(LEGACY, ForwardingModes.of(this.server, target("Lobby")));
    assertEquals(MODERN, ForwardingModes.of(this.server, target("survival")));
  }

  @Test
  void modernNeedsNewClient() {
    assertFalse(ForwardingModes.supports(MODERN, MINECRAFT_1_12_2));
    assertTrue(ForwardingModes.supports(MODERN, MINECRAFT_1_13));
    assertTrue(ForwardingModes.supports(LEGACY, MINECRAFT_1_12_2));
  }

  @Test
  void acceptsOldClientsIfTheyCanJoinServer() {
    configure(MODERN, Map.of());
    assertFalse(ForwardingModes.anySupports(this.server, MINECRAFT_1_12_2));
    assertTrue(ForwardingModes.anySupports(this.server, MINECRAFT_1_13));

    configure(MODERN, Map.of("lobby", MODERN));
    assertFalse(ForwardingModes.anySupports(this.server, MINECRAFT_1_12_2));

    configure(MODERN, Map.of("lobby", LEGACY));
    assertTrue(ForwardingModes.anySupports(this.server, MINECRAFT_1_12_2));

    configure(NONE, Map.of("lobby", MODERN));
    assertTrue(ForwardingModes.anySupports(this.server, MINECRAFT_1_12_2));
  }

  @Test
  void marksForgeClientsOnce() {
    GameProfile profile = GameProfile.forOfflinePlayer("Player");

    GameProfile forgeProfile =
        ForwardingModes.legacyProfile(player(profile, ConnectionTypes.LEGACY_FORGE));
    assertEquals("forgeClient", forgeProfile.getProperties().getFirst().getName());
    assertSame(forgeProfile,
        ForwardingModes.legacyProfile(player(forgeProfile, ConnectionTypes.LEGACY_FORGE)));
    assertSame(profile, ForwardingModes.legacyProfile(player(profile, ConnectionTypes.VANILLA)));
  }

  @Test
  void needsSecret() {
    configure(NONE, Map.of());
    when(this.configuration.getForwardingSecret()).thenReturn(new byte[0]);

    for (PlayerInfoForwarding mode : new PlayerInfoForwarding[] {MODERN, BUNGEEGUARD}) {
      assertThrows(IllegalArgumentException.class,
          () -> ForwardingModes.validate(this.configuration, Map.of("lobby", mode)));
    }
    assertDoesNotThrow(
        () -> ForwardingModes.validate(this.configuration, Map.of("lobby", LEGACY)));
    when(this.configuration.getForwardingSecret()).thenReturn(new byte[1]);
    assertDoesNotThrow(
        () -> ForwardingModes.validate(this.configuration, Map.of("lobby", MODERN)));
  }

  private void configure(PlayerInfoForwarding mode, Map<String, PlayerInfoForwarding> overrides) {
    when(this.configuration.getPlayerInfoForwardingMode()).thenReturn(mode);
    when(this.server.getConfiguration()).thenReturn(this.configuration);
    PearlWireConfiguration pearlWireConfiguration = mock(PearlWireConfiguration.class);
    when(pearlWireConfiguration.serverConnections())
        .thenReturn(new ServerConnectionsConfiguration(Duration.ofSeconds(6), overrides));
    when(this.server.getPearlWireConfiguration()).thenReturn(pearlWireConfiguration);
  }

  private static RegisteredServer target(String name) {
    RegisteredServer target = mock(RegisteredServer.class);
    when(target.getServerInfo())
        .thenReturn(new ServerInfo(name, InetSocketAddress.createUnresolved("localhost", 1)));
    return target;
  }

  private static ConnectedPlayer player(GameProfile profile, ConnectionType type) {
    ConnectedPlayer player = mock(ConnectedPlayer.class);
    when(player.getGameProfile()).thenReturn(profile);
    MinecraftConnection connection = mock(MinecraftConnection.class);
    when(connection.getType()).thenReturn(type);
    when(player.getConnection()).thenReturn(connection);
    return player;
  }
}
