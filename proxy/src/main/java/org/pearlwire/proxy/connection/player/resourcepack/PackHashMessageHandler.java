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
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import java.nio.charset.StandardCharsets;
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

  public PackHashMessageHandler(VelocityServer server) {
    this.server = server;
  }

  /**
   * Registers the channel of the announcements if the proxy uses them. Servers can only send
   * messages on registered channels.
   */
  public void registerChannel() {
    if (isEnabled()) {
      this.server.getChannelRegistrar().register(PACK_HASH_CHANNEL);
    }
  }

  /**
   * Tells a server that the proxy reads announcements when its first player from this proxy joins.
   *
   * @param connection the connection of the player who joined
   */
  public void onServerJoin(VelocityServerConnection connection) {
    if (isEnabled() && connection.getServer().getPlayersConnected().size() == 1) {
      connection.sendPluginMessage(HANDSHAKE_CHANNEL, new byte[0]);
    }
  }

  /**
   * Handles a plugin message from a server.
   *
   * @param packet the message
   * @param connection the connection to the server that sent it
   * @return {@code true} if it was an announcement, which the client must not receive
   */
  public boolean process(PluginMessagePacket packet, VelocityServerConnection connection) {
    if (!packet.getChannel().equals(PACK_HASH_CHANNEL.getId()) || !isEnabled()) {
      return false;
    }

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
    return true;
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
