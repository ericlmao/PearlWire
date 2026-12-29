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

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.protocol.util.PluginMessageUtil;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Receives the plugin messages in which Nexo servers announce the hashes of their obfuscated
 * resource pack.
 */
public final class PackHashMessageHandler {

  private static final Logger logger = LogManager.getLogger(PackHashMessageHandler.class);
  private static final Gson GSON = new Gson();

  static final ChannelIdentifier PACK_HASH_CHANNEL =
      MinecraftChannelIdentifier.create("nexo", "pack_hash");
  static final ChannelIdentifier HANDSHAKE_CHANNEL =
      MinecraftChannelIdentifier.create("nexo", "proxy_handshake");

  private final VelocityServer server;
  // The names of the servers that listen to the handshake, and of those that received it
  private final Set<String> listeningServers = ConcurrentHashMap.newKeySet();
  private final Set<String> greetedServers = ConcurrentHashMap.newKeySet();

  public PackHashMessageHandler(VelocityServer server) {
    this.server = server;
  }

  /**
   * Registers the channel of the announcements if the proxy uses them. Servers can only send
   * messages on registered channels.
   */
  public void onConfigurationLoad() {
    if (isEnabled()) {
      this.server.getChannelRegistrar().register(PACK_HASH_CHANNEL);
    } else {
      this.greetedServers.clear();
    }
  }

  /**
   * Called when a player has joined a server.
   *
   * @param connection the connection of the player
   */
  public void onServerJoin(VelocityServerConnection connection) {
    if (this.listeningServers.contains(connection.getServerInfo().getName())) {
      greet(connection);
    }
  }

  /**
   * Tells a server that the proxy reads announcements. This happens again when the first player
   * joins, because the server may have restarted since the last one left.
   */
  private void greet(VelocityServerConnection connection) {
    if (!isEnabled()) {
      return;
    }
    boolean first = this.greetedServers.add(connection.getServerInfo().getName());
    if (first || connection.getServer().getPlayersConnected().size() == 1) {
      connection.sendPluginMessage(HANDSHAKE_CHANNEL, new byte[0]);
    }
  }

  /**
   * Reads a plugin message from a server if it is an announcement or registers the channel of the
   * handshake.
   *
   * @param packet the message
   * @param connection the connection to the server that sent it
   */
  public void process(PluginMessagePacket packet, VelocityServerConnection connection) {
    if (PluginMessageUtil.isRegister(packet)) {
      onRegister(packet, connection);
    } else if (packet.getChannel().equals(PACK_HASH_CHANNEL.getId()) && isEnabled()) {
      onAnnouncement(packet, connection);
    }
  }

  private void onRegister(PluginMessagePacket packet, VelocityServerConnection connection) {
    String[] channels = packet.content().toString(StandardCharsets.UTF_8).split("\0");
    // Other servers may disconnect the player when they receive a message on an unknown channel
    if (Arrays.asList(channels).contains(HANDSHAKE_CHANNEL.getId())
        && this.listeningServers.add(connection.getServerInfo().getName())
        && connection.ensureConnected().getState() == StateRegistry.PLAY) {
      greet(connection);
    }
  }

  private void onAnnouncement(PluginMessagePacket packet, VelocityServerConnection connection) {
    try {
      Announcement announcement = GSON.fromJson(
          packet.content().toString(StandardCharsets.UTF_8), Announcement.class);
      if (announcement != null && announcement.isObfuscated()) {
        this.server.getObfuscatedPackRegistry()
            .register(announcement.obfuscated(), announcement.unobfuscated());
      }
    } catch (JsonParseException | IllegalArgumentException e) {
      logger.warn("{} sent an invalid resource pack hash: {}",
          connection.getServerInfo().getName(), e.getMessage());
    }
  }

  private boolean isEnabled() {
    return this.server.getPearlWireConfiguration().resourcePacks().usesObfuscatedHashes();
  }

  private record Announcement(@Nullable String obfuscated, @Nullable String unobfuscated) {

    private boolean isObfuscated() {
      return this.obfuscated != null && this.unobfuscated != null && !this.unobfuscated.isEmpty();
    }
  }
}
