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

package org.pearlwire.proxy.connection.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.util.ServerLink.Type;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.chat.ComponentHolder;
import com.velocitypowered.proxy.protocol.packet.config.ClientboundServerLinksPacket;
import com.velocitypowered.proxy.protocol.packet.config.ClientboundServerLinksPacket.ServerLink;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pearlwire.proxy.config.ServerLinksConfiguration;
import org.pearlwire.proxy.config.ServerLinksConfiguration.Link;

class PlayerServerLinksTest {

  private static final Link DISCORD =
      new Link(null, Component.text("Discord"), "https://discord.example.com", Set.of());
  private static final Link BUGS =
      new Link(Type.BUG_REPORT, null, "https://bugs.example.com", Set.of("lobby"));

  private final EmbeddedChannel channel = new EmbeddedChannel();
  private final VelocityServer server = mock(VelocityServer.class, RETURNS_DEEP_STUBS);
  private final ConnectedPlayer player = mock(ConnectedPlayer.class, RETURNS_DEEP_STUBS);
  private final VelocityServerConnection lobby = connection("Lobby");
  private final VelocityServerConnection survival = connection("survival");
  // The URLs of each packet
  private final List<List<String>> sent = new ArrayList<>();
  private PlayerServerLinks links;

  private static VelocityServerConnection connection(String name) {
    VelocityServerConnection connection = mock(VelocityServerConnection.class);
    when(connection.getServerInfo())
        .thenReturn(new ServerInfo(name, new InetSocketAddress("localhost", 25565)));
    return connection;
  }

  private static ClientboundServerLinksPacket packet(String... urls) {
    return new ClientboundServerLinksPacket(Arrays.stream(urls)
        .map(url -> new ServerLink(-1,
            new ComponentHolder(ProtocolVersion.MINECRAFT_1_21, Component.text(url)), url))
        .toList());
  }

  @BeforeEach
  void setUp() {
    when(this.player.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_1_21);
    doAnswer(call -> call.getArgument(0)).when(this.player).translateMessage(any());
    when(this.player.getConnection().getState()).thenReturn(StateRegistry.PLAY);
    when(this.player.getConnection().eventLoop()).thenReturn(this.channel.eventLoop());
    when(this.player.getConnection().write(any())).thenAnswer(call -> {
      ClientboundServerLinksPacket packet = call.getArgument(0);
      this.sent.add(packet.getServerLinks().stream().map(ServerLink::url).toList());
      return null;
    });
    this.links = new PlayerServerLinks(this.server, this.player);
    when(this.player.getPlayerServerLinks()).thenReturn(this.links);
    configure(DISCORD, BUGS);
  }

  @AfterEach
  void tearDown() {
    this.channel.finishAndReleaseAll();
  }

  private void configure(Link... configured) {
    when(this.server.getPearlWireConfiguration().serverLinks())
        .thenReturn(new ServerLinksConfiguration(List.of(configured)));
  }

  private void reload(Link... configured) {
    configure(configured);
    PlayerServerLinks.reload(List.of(this.player));
    this.channel.runPendingTasks();
  }

  private void setByPlugin(VelocityServerConnection current) {
    when(this.player.getConnectionInFlightOrConnectedServer()).thenReturn(current);
    this.links.onPluginLinks();
  }

  @Test
  void sendsLinksOfServer() {
    this.links.onConfigurationFinish(this.lobby);
    this.links.onConfigurationFinish(this.survival);

    assertEquals(List.of(List.of(DISCORD.url(), BUGS.url()), List.of(DISCORD.url())), this.sent);
  }

  @Test
  void clearsLinksOfPreviousServer() {
    configure(BUGS);
    this.links.onConfigurationFinish(this.lobby);
    this.links.onConfigurationFinish(this.survival);

    assertEquals(List.of(List.of(BUGS.url()), List.of()), this.sent);
  }

  @Test
  void addsLinksThatServerSends() {
    this.links.onServerLinks(this.survival, packet("https://a.example.com", DISCORD.url()));
    this.links.onConfigurationFinish(this.survival);
    this.links.onServerLinks(this.survival, packet("https://b.example.com"));
    this.links.onConfigurationFinish(this.lobby);

    assertEquals(List.of(
        List.of(DISCORD.url(), "https://a.example.com"),
        List.of(DISCORD.url(), "https://b.example.com"),
        List.of(DISCORD.url(), BUGS.url())), this.sent);
  }

  @Test
  void onlyForwardsLinksWithoutConfiguration() {
    configure();
    this.links.onConfigurationFinish(this.lobby);
    this.links.onServerLinks(this.survival, packet("https://a.example.com"));
    this.links.onConfigurationFinish(this.survival);
    this.links.onConfigurationFinish(this.lobby);

    assertEquals(List.of(List.of("https://a.example.com")), this.sent);
  }

  @Test
  void ignoresOldClients() {
    when(this.player.getProtocolVersion()).thenReturn(ProtocolVersion.MINECRAFT_1_20_5);
    this.links.onConfigurationFinish(this.lobby);
    reload(DISCORD);

    assertEquals(List.of(), this.sent);
  }

  @Test
  void keepsLinksOfPluginUntilServerSwitch() {
    setByPlugin(this.lobby);
    this.links.onConfigurationFinish(this.lobby);
    reload(DISCORD);
    assertEquals(List.of(), this.sent);

    this.links.onConfigurationFinish(this.survival);
    assertEquals(List.of(List.of(DISCORD.url())), this.sent);
  }

  @Test
  void keepsLinksOfPluginFromBeforeFirstServer() {
    setByPlugin(null);
    this.links.onConfigurationFinish(this.lobby);
    assertEquals(List.of(), this.sent);
  }

  @Test
  void serverReplacesLinksOfPlugin() {
    setByPlugin(this.survival);
    this.links.onServerLinks(this.survival, packet("https://a.example.com"));

    assertEquals(List.of(List.of(DISCORD.url(), "https://a.example.com")), this.sent);
  }

  @Test
  void reloadKeepsLinksOfServer() {
    configure();
    this.links.onServerLinks(this.lobby, packet("https://a.example.com"));
    this.links.onConfigurationFinish(this.lobby);
    this.sent.clear();

    reload(BUGS);
    reload();
    assertEquals(
        List.of(List.of(BUGS.url(), "https://a.example.com"), List.of("https://a.example.com")),
        this.sent);
  }

  @Test
  void reloadAddsFirstLinks() {
    configure();
    this.links.onConfigurationFinish(this.lobby);
    reload(DISCORD);

    assertEquals(List.of(List.of(DISCORD.url())), this.sent);
  }
}
