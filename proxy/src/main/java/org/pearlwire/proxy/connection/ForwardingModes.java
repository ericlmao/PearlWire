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

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.PlayerInfoForwarding;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Finds out how the proxy forwards the data of players to a server. Servers use the mode in {@code
 * velocity.toml} unless {@code pearlwire.toml} has one for them.
 */
public final class ForwardingModes {

  private static final Logger logger = LogManager.getLogger(ForwardingModes.class);

  private ForwardingModes() {
  }

  /**
   * Returns the mode for a server.
   *
   * @param server the proxy
   * @param target the server that players connect to
   * @return the mode
   */
  public static PlayerInfoForwarding of(VelocityServer server, RegisteredServer target) {
    String name = target.getServerInfo().getName().toLowerCase(Locale.ROOT);
    PlayerInfoForwarding mode = overrides(server).get(name);
    return mode != null ? mode : server.getConfiguration().getPlayerInfoForwardingMode();
  }

  /**
   * Checks if a client can receive the data of a mode. Modern forwarding needs Minecraft 1.13.
   *
   * @param mode the mode
   * @param version the version of the client
   * @return {@code true} if the mode supports the client
   */
  public static boolean supports(PlayerInfoForwarding mode, ProtocolVersion version) {
    return mode != PlayerInfoForwarding.MODERN
        || version.noLessThan(ProtocolVersion.MINECRAFT_1_13);
  }

  /**
   * Checks if the mode of at least one server supports a client.
   *
   * @param server the proxy
   * @param version the version of the client
   * @return {@code false} if the client can't join any server
   */
  public static boolean anySupports(VelocityServer server, ProtocolVersion version) {
    return supports(server.getConfiguration().getPlayerInfoForwardingMode(), version)
        || overrides(server).values().stream().anyMatch(mode -> supports(mode, version));
  }

  /**
   * Returns the profile for a server with legacy forwarding. Forge servers recognize their clients
   * by a property. The player already has it from the login if it's the mode in {@code
   * velocity.toml}.
   *
   * @param player the player
   * @return the profile to send to the server
   */
  public static GameProfile legacyProfile(ConnectedPlayer player) {
    GameProfile profile = player.getGameProfile();
    Set<String> properties = profile.getProperties().stream()
        .map(GameProfile.Property::getName).collect(Collectors.toSet());
    GameProfile forgeProfile = player.getConnection().getType()
        .addGameProfileTokensIfRequired(profile, PlayerInfoForwarding.LEGACY);
    boolean isComplete = forgeProfile.getProperties().stream()
        .allMatch(property -> properties.contains(property.getName()));
    return isComplete ? profile : forgeProfile;
  }

  /**
   * Checks the modes of the servers, and warns about those that are less secure than the mode in
   * {@code velocity.toml} or have no effect.
   *
   * @param configuration the settings of {@code velocity.toml}
   * @param modes the modes of the servers in {@code pearlwire.toml}
   * @throws IllegalArgumentException if a mode needs a forwarding secret and there is none
   */
  public static void validate(VelocityConfiguration configuration,
      Map<String, PlayerInfoForwarding> modes) {
    if (modes.values().stream().anyMatch(ForwardingModes::usesSecret)
        && configuration.getForwardingSecret().length == 0) {
      throw new IllegalArgumentException("You don't have a forwarding secret set. The modes modern"
          + " and bungeeguard in server-connections.forwarding-modes need one.");
    }

    Set<String> servers = configuration.getServers().keySet().stream()
        .map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
    PlayerInfoForwarding defaultMode = configuration.getPlayerInfoForwardingMode();
    modes.forEach((name, mode) -> {
      if (!servers.contains(name)) {
        logger.warn("server-connections.forwarding-modes has a mode for \"{}\", but velocity.toml "
            + "has no server with this name. Check the spelling, or the server uses {}.", name,
            defaultMode);
      }
      if (usesSecret(defaultMode) && !usesSecret(mode)) {
        logger.warn("The server \"{}\" uses the player info forwarding mode {}, which is less "
            + "secure than {}. Make sure that only the proxy can connect to it, or anyone can join "
            + "it as any player.", name, mode, defaultMode);
      }
    });
  }

  private static boolean usesSecret(PlayerInfoForwarding mode) {
    return switch (mode) {
      case MODERN, BUNGEEGUARD -> true;
      case LEGACY, NONE -> false;
    };
  }

  private static Map<String, PlayerInfoForwarding> overrides(VelocityServer server) {
    return server.getPearlWireConfiguration().serverConnections().forwardingModes();
  }
}
