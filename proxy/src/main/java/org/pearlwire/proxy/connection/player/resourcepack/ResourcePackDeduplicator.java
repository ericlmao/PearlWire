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

import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.player.ResourcePackInfo;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ResourcePackHandler;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.RemoveResourcePackPacket;
import io.netty.util.concurrent.ScheduledFuture;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.proxy.config.PearlWireConfiguration;

/**
 * Prevents that a player loads a resource pack again that the client already has.
 *
 * <p>Servers often remove all packs before they send their own. If the proxy passed that on, the
 * client would unload the pack and then load the same one again. Instead, the client keeps the
 * removed packs for a moment. If the server sends one of them again, nothing happens on the client.
 * The others are removed once the server sends a different pack or the time is over.</p>
 *
 * <p>The client applies packs in the order in which it receives them, so later packs override
 * earlier ones. A pack is only kept if that doesn't change the order the server expects.</p>
 */
public final class ResourcePackDeduplicator {

  private static final int REMOVAL_DELAY_SECONDS = 3;

  private final ConnectedPlayer player;
  private final VelocityServer server;
  private final ResourcePackHandler handler;
  private final boolean supportsMultiplePacks;

  // The packs of the client by the ID it knows them by, from the lowest to the highest priority.
  // Only used for clients that support multiple packs.
  private final Map<UUID, ClientPack> packs = new LinkedHashMap<>();
  private @Nullable VelocityServerConnection currentServer;
  private @Nullable ScheduledFuture<?> removalTask;

  /**
   * Creates the deduplicator of a player.
   *
   * @param player the player
   * @param server the proxy
   * @param handler the resource pack handler of the player
   */
  public ResourcePackDeduplicator(ConnectedPlayer player, VelocityServer server,
      ResourcePackHandler handler) {
    this.player = player;
    this.server = server;
    this.handler = handler;
    this.supportsMultiplePacks =
        player.getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_1_20_3);
  }

  /**
   * Checks if the client already has a pack that a server wants to send. If it does, the pack must
   * not be sent, and the server must be told that it was loaded.
   *
   * @param pack the pack
   * @param serverId the ID the server uses for the pack, {@code null} before 1.20.3
   * @param connection the connection to the server
   * @return {@code true} if the client has the pack
   */
  public synchronized boolean isDuplicate(ResourcePackInfo pack, @Nullable UUID serverId,
      VelocityServerConnection connection) {
    if (!settings().blockDuplicates()) {
      return this.handler.hasPackAppliedByHash(pack.getHash());
    }
    if (!this.supportsMultiplePacks) {
      return this.handler.getAppliedResourcePacks().stream()
          .anyMatch(applied -> isSameContent(applied, pack));
    }

    setCurrentServer(connection);
    ClientPack duplicate = null;
    boolean belowPackOfServer = false;
    for (ClientPack candidate : this.packs.values()) {
      if (candidate.loaded && isSameContent(candidate.info, pack)) {
        duplicate = candidate;
        belowPackOfServer = false;
      } else if (candidate.sentByCurrentServer) {
        belowPackOfServer = true;
      }
    }
    if (duplicate == null) {
      return false;
    }
    if (belowPackOfServer && !duplicate.sentByCurrentServer) {
      // The server expects this pack to override the packs it sent before
      removeFromClient(duplicate);
      return false;
    }

    if (!duplicate.sentByCurrentServer) {
      duplicate.serverIds.clear();
      duplicate.sentByCurrentServer = true;
      duplicate.removalRequested = false;
    }
    duplicate.serverIds.add(serverId);
    return true;
  }

  /**
   * Handles the request of a server to remove packs.
   *
   * @param serverId the ID the server uses for the pack, {@code null} to remove all packs
   * @param connection the connection to the server
   * @return {@code true} if the request was handled, {@code false} if the caller has to remove the
   *     packs
   */
  public synchronized boolean handleRemoval(@Nullable UUID serverId,
      VelocityServerConnection connection) {
    if (!settings().blockDuplicates() || !this.supportsMultiplePacks) {
      return false;
    }

    setCurrentServer(connection);
    if (serverId == null) {
      if (this.packs.values().stream().noneMatch(ClientPack::canBeKept)) {
        return false;
      }
      List.copyOf(this.packs.values()).forEach(this::requestRemoval);
      return true;
    }

    ClientPack pack = findByServerId(serverId);
    if (pack == null) {
      // If the client has a pack with this ID, the server now uses that pack with another ID
      return this.packs.containsKey(serverId);
    }
    pack.serverIds.remove(serverId);
    if (pack.serverIds.isEmpty()) {
      requestRemoval(pack);
    }
    return true;
  }

  /**
   * Restarts the time in which a server can send removed packs again, because the player just
   * finished joining it.
   */
  public synchronized void onServerJoin() {
    if (this.packs.values().stream().anyMatch(pack -> pack.removalRequested)) {
      scheduleRemoval();
    }
  }

  /**
   * Called before a pack is sent to the client.
   *
   * @param pack the pack
   */
  public synchronized void onSend(ResourcePackInfo pack) {
    if (!this.supportsMultiplePacks) {
      return;
    }

    ClientPack replaced = findByServerId(pack.getId());
    if (replaced != null && !replaced.info.getId().equals(pack.getId())) {
      replaced.serverIds.remove(pack.getId());
      if (replaced.serverIds.isEmpty()) {
        removeFromClient(replaced);
      }
    }
    // The client replaces the pack with the same ID by itself
    this.packs.remove(pack.getId());
    // The removed packs would be below the new one, which is not what the server would expect if it
    // sent them again
    removeRequestedPacks();
    this.packs.put(pack.getId(), new ClientPack(pack));
  }

  /**
   * Called when the client reports the status of a pack.
   *
   * @param id the ID of the pack
   * @param status the status
   */
  public synchronized void onResponse(UUID id, PlayerResourcePackStatusEvent.Status status) {
    if (status == PlayerResourcePackStatusEvent.Status.SUCCESSFUL) {
      ClientPack pack = this.packs.get(id);
      if (pack != null) {
        pack.loaded = true;
      }
    } else if (!status.isIntermediate()) {
      this.packs.remove(id);
    }
  }

  /**
   * Called when a pack is removed from the client.
   *
   * @param id the ID of the pack
   */
  public synchronized void onRemove(UUID id) {
    this.packs.remove(id);
  }

  /**
   * Called when all packs are removed from the client.
   */
  public synchronized void onClear() {
    this.packs.clear();
  }

  /**
   * Checks if a server has removed a pack that the client still has.
   *
   * @param id the ID of the pack
   * @return {@code true} if the pack will be removed unless the server sends it again
   */
  public synchronized boolean isRemovalRequested(UUID id) {
    ClientPack pack = this.packs.get(id);
    return pack != null && pack.removalRequested;
  }

  private void setCurrentServer(VelocityServerConnection connection) {
    if (this.currentServer != connection) {
      this.currentServer = connection;
      this.packs.values().forEach(pack -> pack.sentByCurrentServer = false);
    }
  }

  private void requestRemoval(ClientPack pack) {
    if (!pack.canBeKept()) {
      removeFromClient(pack);
      return;
    }
    pack.serverIds.clear();
    pack.sentByCurrentServer = false;
    pack.removalRequested = true;
    scheduleRemoval();
  }

  private void scheduleRemoval() {
    if (this.removalTask != null) {
      this.removalTask.cancel(false);
    }
    this.removalTask = this.player.getConnection().eventLoop()
        .schedule(this::onRemovalDelayOver, REMOVAL_DELAY_SECONDS, TimeUnit.SECONDS);
  }

  private synchronized void onRemovalDelayOver() {
    if (this.player.getConnection().isClosed()) {
      return;
    }
    if (this.player.getConnectionInFlight() != null
        || this.player.getConnection().getState() != StateRegistry.PLAY) {
      // The player is still joining a server, which may send the packs later
      onServerJoin();
      return;
    }
    removeRequestedPacks();
  }

  private void removeRequestedPacks() {
    for (ClientPack pack : List.copyOf(this.packs.values())) {
      if (pack.removalRequested) {
        removeFromClient(pack);
      }
    }
  }

  private void removeFromClient(ClientPack pack) {
    UUID id = pack.info.getId();
    this.handler.remove(id);
    this.packs.remove(id);
    this.player.getConnection().write(new RemoveResourcePackPacket(id));
  }

  private @Nullable ClientPack findByServerId(UUID serverId) {
    for (ClientPack pack : this.packs.values()) {
      if (pack.serverIds.contains(serverId)) {
        return pack;
      }
    }
    return null;
  }

  private boolean isSameContent(ResourcePackInfo first, ResourcePackInfo second) {
    if (settings().usesObfuscatedHashes()) {
      return this.server.getObfuscatedPackRegistry()
          .isSameContent(first.getHash(), second.getHash());
    }
    return first.getHash() != null && Arrays.equals(first.getHash(), second.getHash());
  }

  private PearlWireConfiguration.ResourcePacks settings() {
    return this.server.getPearlWireConfiguration().resourcePacks();
  }

  /**
   * A pack that was sent to the client.
   */
  private static final class ClientPack {

    private final ResourcePackInfo info;
    // The IDs the current server uses for the pack. They differ from the ID of the client if
    // another server sent the pack first.
    private final Set<UUID> serverIds = new HashSet<>();
    private boolean sentByCurrentServer;
    private boolean loaded;
    private boolean removalRequested;

    private ClientPack(ResourcePackInfo info) {
      this.info = info;
      this.serverIds.add(info.getId());
      this.sentByCurrentServer =
          info.getOriginalOrigin() == ResourcePackInfo.Origin.DOWNSTREAM_SERVER;
    }

    private boolean canBeKept() {
      return this.loaded && this.info.getHash() != null;
    }
  }
}
