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

package org.pearlwire.proxy.connection.client;

import com.velocitypowered.api.proxy.player.ResourcePackInfo;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.player.resourcepack.VelocityResourcePackInfo;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ResourcePackHandler;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.resource.ResourcePackRequest;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.api.event.player.configuration.PlayerConfigurationResourcePackEvent;

/**
 * Sends the resource packs of {@link PlayerConfigurationResourcePackEvent} and keeps the player in
 * the configuration state until the client has loaded them.
 *
 * <p>Most servers wait for the client's known packs and keep the connection alive while they do. So
 * the proxy holds back that response, and the server doesn't notice more than a slow client.</p>
 *
 * <p>Once a server since 1.20.5 has finished the configuration, it can't send anything and gives up
 * after 15 seconds. Older clients don't tell the proxy their known packs, and their server can also
 * be a newer one that supports them with a plugin. So the limit is short for all of them.</p>
 *
 * <p>The methods have to be called on the event loop of the player.</p>
 */
public final class ConfigurationResourcePacks {

  private static final Logger logger = LogManager.getLogger(ConfigurationResourcePacks.class);

  static final int MAX_SECONDS = 60;
  static final int MAX_SECONDS_AFTER_FINISH = 9;

  private final VelocityServer server;
  private final ConnectedPlayer player;
  // The server that the packs are for
  private @Nullable VelocityServerConnection target;
  private @Nullable CompletableFuture<Void> future;
  private @Nullable ScheduledFuture<?> task;
  private CompletableFuture<Void> hold = new CompletableFuture<>();
  private List<ResourcePackInfo> packs = List.of();
  private int secondsLeft;

  /**
   * Creates the packs of a player.
   *
   * @param server the proxy
   * @param player the player
   */
  public ConfigurationResourcePacks(VelocityServer server, ConnectedPlayer player) {
    this.server = server;
    this.player = player;
  }

  /**
   * Lets plugins choose packs and waits for the client to load them. This only happens once until
   * {@link #reset()}, unless another server continues the configuration.
   *
   * @param connection the connection to the server that configures the player
   * @param isFinished whether the server has finished the configuration
   * @return completes when the configuration can continue. This never happens if the player leaves or
   *     continues with another server while the client loads the packs.
   */
  public CompletableFuture<Void> apply(@Nullable VelocityServerConnection connection,
      boolean isFinished) {
    if (connection == null) {
      return CompletableFuture.completedFuture(null);
    }
    if (this.future != null && this.target == connection) {
      return this.future;
    }

    stop();
    this.target = connection;
    boolean isFirstJoin = connection.getPreviousServer().isEmpty()
        && connection != this.player.getConnectedServer();
    this.future = this.server.getEventManager()
        .fire(new PlayerConfigurationResourcePackEvent(this.player, connection, isFirstJoin))
        .thenComposeAsync(event -> send(connection, event.getResourcePacks(), isFinished),
            this.player.getConnection().eventLoop())
        .exceptionally(failure -> {
          logger.error("Unable to send resource packs to {} during the configuration", this.player,
              failure);
          return null;
        });
    return this.future;
  }

  private CompletableFuture<Void> send(VelocityServerConnection connection,
      @Nullable ResourcePackRequest request, boolean isFinished) {
    if (this.target != connection) {
      return new CompletableFuture<>();
    }
    if (request == null || this.player.getConnection().isClosed()) {
      return CompletableFuture.completedFuture(null);
    }

    ResourcePackHandler handler = this.player.resourcePackHandler();
    List<ResourcePackInfo> sentForPreviousTarget = this.packs;
    this.packs = request.packs().stream()
        .map(pack -> VelocityResourcePackInfo.fromAdventureRequest(request, pack))
        .filter(pack -> !handler.hasPackAppliedByHash(pack.getHash()))
        .toList();
    for (ResourcePackInfo pack : this.packs) {
      boolean isLoading = handler.isWaitingForResponse(pack.getId())
          && sentForPreviousTarget.stream().anyMatch(sent -> sent.getId().equals(pack.getId())
              && Arrays.equals(sent.getHash(), pack.getHash()));
      if (!isLoading) {
        handler.queueResourcePack(pack);
      }
    }

    this.hold = new CompletableFuture<>();
    this.secondsLeft = isFinished ? MAX_SECONDS_AFTER_FINISH : MAX_SECONDS;
    this.task = this.player.getConnection().eventLoop()
        .scheduleAtFixedRate(this::tick, 1, 1, TimeUnit.SECONDS);
    update();
    return this.hold;
  }

  private void tick() {
    if (this.player.getConnection().isClosed()) {
      stop();
      return;
    }
    // Not every server does this while it waits
    this.player.sendKeepAlive();
    this.secondsLeft--;
    update();
  }

  /** Checks if the client still loads packs, after it has sent a response. */
  public void update() {
    if (this.task == null) {
      return;
    }
    // Packs can also be removed before the client has loaded them
    boolean isLoading = this.packs.stream()
        .anyMatch(pack -> this.player.resourcePackHandler().isWaitingForResponse(pack.getId()));
    if (isLoading && this.secondsLeft > 0) {
      return;
    }
    if (isLoading) {
      logger.info("{} joins the server before the client has loaded all resource packs", this.player);
    }
    stop();
    if (this.target == this.player.getConnectionInFlight()
        || this.target == this.player.getConnectedServer()) {
      this.hold.complete(null);
    }
  }

  private void stop() {
    if (this.task != null) {
      this.task.cancel(false);
      this.task = null;
    }
  }

  /** Prepares for the next configuration, because the player has entered the play state. */
  public void reset() {
    stop();
    this.target = null;
    this.future = null;
    this.packs = List.of();
  }
}
