/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.event.player.configuration;

import com.google.common.base.Preconditions;
import com.velocitypowered.api.event.annotation.AwaitingEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.resource.ResourcePackRequestLike;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * This event is executed while a server configures a player, after
 * {@link com.velocitypowered.api.event.player.configuration.PlayerConfigurationEvent}. Plugins can
 * use it to send resource packs that the client loads before the player joins the server.
 *
 * <p>Velocity will wait for this event, and then until the client has loaded all packs or failed to.
 * If that takes longer than a minute, the player joins the server while the client still loads
 * them. The limit is only a few seconds for clients older than 1.20.5, and for servers that don't ask
 * the client for its known packs, because these servers may not wait that long.</p>
 *
 * <p>The event is executed every time a player joins a server, and when a server configures a player
 * again. Packs that the client has already loaded are not sent again. They need a hash for that.</p>
 *
 * @sinceMinecraft 1.20.2
 */
@AwaitingEvent
public final class PlayerConfigurationResourcePackEvent {

  private final Player player;
  private final ServerConnection server;
  private final boolean firstJoin;
  private @Nullable ResourcePackRequest resourcePacks;

  /**
   * Creates the event.
   *
   * @param player the player
   * @param server the server that is configuring the player
   * @param firstJoin whether the player has not been on a server yet
   */
  public PlayerConfigurationResourcePackEvent(Player player, ServerConnection server,
      boolean firstJoin) {
    this.player = Preconditions.checkNotNull(player, "player");
    this.server = Preconditions.checkNotNull(server, "server");
    this.firstJoin = firstJoin;
  }

  public Player getPlayer() {
    return this.player;
  }

  public ServerConnection getServer() {
    return this.server;
  }

  /**
   * Checks if the player has just connected to the proxy and has not been on a server yet.
   *
   * @return {@code false} if the player switches servers or their server configures them again
   */
  public boolean isFirstJoin() {
    return this.firstJoin;
  }

  /**
   * Returns the resource packs that the client will load.
   *
   * @return the packs, or {@code null} if there are none
   */
  public @Nullable ResourcePackRequest getResourcePacks() {
    return this.resourcePacks;
  }

  /**
   * Sets the resource packs that the client has to load before the player joins the server. They are
   * added to those the client already has, like with
   * {@link Player#sendResourcePacks(ResourcePackRequest)}.
   *
   * @param resourcePacks the packs, or {@code null} for none. This can also be a
   *                      {@link com.velocitypowered.api.proxy.player.ResourcePackInfo}.
   */
  public void setResourcePacks(@Nullable ResourcePackRequestLike resourcePacks) {
    this.resourcePacks = resourcePacks == null ? null : resourcePacks.asResourcePackRequest();
  }

  @Override
  public String toString() {
    return "PlayerConfigurationResourcePackEvent{"
        + "player=" + this.player
        + ", server=" + this.server
        + ", firstJoin=" + this.firstJoin
        + ", resourcePacks=" + this.resourcePacks
        + '}';
  }
}
