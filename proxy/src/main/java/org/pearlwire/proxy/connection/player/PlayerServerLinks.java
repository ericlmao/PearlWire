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

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.chat.ComponentHolder;
import com.velocitypowered.proxy.protocol.packet.config.ClientboundServerLinksPacket;
import com.velocitypowered.proxy.protocol.packet.config.ClientboundServerLinksPacket.ServerLink;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.proxy.config.ServerLinksConfiguration;

/**
 * The links in the pause menu of a player. Each packet replaces all links of the client, so this
 * puts the links of the configuration in front of those that the server sends. If a plugin of the
 * proxy sets the links of the player, they stay as they are until the player switches servers or the
 * server sends links.
 */
public final class PlayerServerLinks {

  private final VelocityServer server;
  private final ConnectedPlayer player;
  // The server that the other fields are about
  private @Nullable VelocityServerConnection connection;
  private List<ServerLink> sentByServer = List.of();
  private boolean isSetByPlugin;
  private boolean isSent;

  /**
   * Creates the links of a player who has none yet.
   *
   * @param server the proxy
   * @param player the player
   */
  public PlayerServerLinks(VelocityServer server, ConnectedPlayer player) {
    this.server = server;
    this.player = player;
  }

  private void select(@Nullable VelocityServerConnection newConnection) {
    if (newConnection == this.connection) {
      return;
    }
    // Links that a plugin sets before the player has a server are for the first one
    if (this.connection != null || !this.isSetByPlugin) {
      this.sentByServer = List.of();
      this.isSetByPlugin = false;
      this.isSent = false;
    }
    this.connection = newConnection;
  }

  /** Keeps the links that a plugin of the proxy is about to send. */
  public synchronized void onPluginLinks() {
    select(this.player.getConnectionInFlightOrConnectedServer());
    this.isSetByPlugin = true;
    this.isSent = true;
  }

  /**
   * Sends the links of a server, together with the configured ones.
   *
   * @param source the connection to the server
   * @param packet the links that the server has sent
   */
  public synchronized void onServerLinks(VelocityServerConnection source,
      ClientboundServerLinksPacket packet) {
    select(source);
    this.isSetByPlugin = false;
    this.sentByServer = List.copyOf(packet.getServerLinks());
    send(source);
  }

  /**
   * Sends the configured links if the server has not sent any. Otherwise, the client would keep those
   * of the previous server.
   *
   * @param target the connection to the server that has finished the configuration of the player
   */
  public synchronized void onConfigurationFinish(VelocityServerConnection target) {
    select(target);
    if (!this.isSent && supportsLinks() && !configuration().links().isEmpty()) {
      send(target);
    }
  }

  private synchronized void onReload() {
    if (this.connection != null && !this.isSetByPlugin) {
      send(this.connection);
    }
  }

  private void send(VelocityServerConnection target) {
    List<ServerLink> links = new ArrayList<>();
    for (ServerLinksConfiguration.Link link
        : configuration().forServer(target.getServerInfo().getName())) {
      links.add(new ServerLink(link.type() == null ? -1 : link.type().ordinal(),
          link.label() == null ? null : new ComponentHolder(this.player.getProtocolVersion(),
              this.player.translateMessage(link.label())), link.url()));
    }
    Set<String> urls = links.stream().map(ServerLink::url).collect(Collectors.toSet());
    this.sentByServer.stream().filter(link -> !urls.contains(link.url())).forEach(links::add);
    this.isSent = true;
    this.player.getConnection().write(new ClientboundServerLinksPacket(links));
  }

  private ServerLinksConfiguration configuration() {
    return this.server.getPearlWireConfiguration().serverLinks();
  }

  private boolean supportsLinks() {
    return this.player.getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_1_21);
  }

  /**
   * Sends the new links to all players after the configuration has changed.
   *
   * @param players the players on the proxy
   */
  public static void reload(Collection<ConnectedPlayer> players) {
    for (ConnectedPlayer player : players) {
      PlayerServerLinks links = player.getPlayerServerLinks();
      if (links.supportsLinks()) {
        player.getConnection().eventLoop().execute(() -> {
          StateRegistry state = player.getConnection().getState();
          if (state == StateRegistry.PLAY || state == StateRegistry.CONFIG) {
            links.onReload();
          }
        });
      }
    }
  }
}
