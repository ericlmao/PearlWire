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
import com.velocitypowered.api.network.HandshakeIntent;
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
 * earlier ones. A pack is only kept if that doesn't change the order of the packs that the server
 * sends. Packs of the previous server that the new one didn't remove keep their place.</p>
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
  // A client that was transferred from another proxy may have packs that this proxy didn't send
  private boolean mayHaveUnknownPacks;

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
    this.mayHaveUnknownPacks = player.getHandshakeIntent() == HandshakeIntent.TRANSFER;
  }

  /**
   * Checks if the client already has a pack that a server wants to send. If it does, the pack must
   * not be sent, and the server must be told that it was loaded.
   *
   * @param pack the pack
   * @param connection the connection to the server
   * @return {@code true} if the client keeps the pack it has
   */
  public synchronized boolean keepsPack(ResourcePackInfo pack,
      VelocityServerConnection connection) {
    if (!settings().blockDuplicates()) {
      return this.handler.hasPackAppliedByHash(pack.getHash());
    }
    if (!this.supportsMultiplePacks) {
      return this.handler.getAppliedResourcePacks().stream()
          .anyMatch(applied -> isSameContent(applied, pack));
    }

    setCurrentServer(connection);
    ClientPack duplicate = findDuplicate(pack);
    if (duplicate != null && !duplicate.sentByCurrentServer && isInWrongPlace(duplicate)) {
      // A pack that a plugin still uses stays, and the server gets its own
      if (!duplicate.usedByPlugin) {
        removeFromClient(duplicate);
      }
      return false;
    }
    if (duplicate == null) {
      return false;
    }

    if (!duplicate.sentByCurrentServer) {
      duplicate.serverIds.clear();
      if (duplicate.usedByPlugin) {
        duplicate.serverIds.add(duplicate.info.getId());
      }
      duplicate.sentByCurrentServer = true;
      duplicate.removalRequested = false;
    }
    releaseServerId(pack.getId(), duplicate);
    duplicate.serverIds.add(pack.getId());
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
    if (!this.supportsMultiplePacks) {
      return false;
    }

    setCurrentServer(connection);
    if (serverId == null) {
      if (!settings().blockDuplicates() || this.mayHaveUnknownPacks
          || this.packs.values().stream().noneMatch(ClientPack::canBeKept)) {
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
    pack.removeServerId(serverId);
    if (pack.serverIds.isEmpty()) {
      requestRemoval(pack);
    } else if (pack.usedByPlugin && pack.serverIds.size() == 1) {
      // Only the plugin still uses the pack
      pack.sentByCurrentServer = false;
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
   * Called before a pack is queued, because the client will replace the pack with the same ID.
   *
   * @param id the ID of the new pack
   */
  public synchronized void beforeQueue(UUID id) {
    if (isSharedWithServer(id)) {
      separateFromServer(id);
    }
  }

  /**
   * Called before a pack is sent to the client.
   *
   * @param pack the pack
   */
  public synchronized void beforeSend(ResourcePackInfo pack) {
    if (!this.supportsMultiplePacks) {
      return;
    }

    // The client replaces the pack with the same ID by itself
    this.packs.remove(pack.getId());
    releaseServerId(pack.getId(), null);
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
    if (!isSharedWithServer(id)) {
      this.packs.remove(id);
      return;
    }

    // A plugin removes its pack, but the server also uses it
    ClientPack pack = this.packs.get(id);
    this.player.getConnection().eventLoop().execute(() -> {
      synchronized (this) {
        beforeQueue(id);
        this.packs.remove(id, pack);
      }
    });
  }

  /**
   * Called when all packs are removed from the client.
   */
  public synchronized void onClear() {
    this.packs.clear();
    this.mayHaveUnknownPacks = false;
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

  private @Nullable ClientPack findDuplicate(ResourcePackInfo pack) {
    ClientPack duplicate = null;
    for (ClientPack candidate : this.packs.values()) {
      if (candidate.loaded && isSameContent(candidate.info, pack)) {
        duplicate = candidate;
      }
    }
    return duplicate;
  }

  /**
   * Checks if a pack is below others that the current server expects it to override.
   */
  private boolean isInWrongPlace(ClientPack pack) {
    boolean above = false;
    for (ClientPack other : this.packs.values()) {
      if (above && (other.sentByCurrentServer
          || (pack.removalRequested && other.usedByPlugin))) {
        return true;
      }
      above |= other == pack;
    }
    return false;
  }

  /**
   * Checks if the current server knows the pack with the given client ID by another ID.
   */
  private boolean isSharedWithServer(UUID clientId) {
    ClientPack pack = this.packs.get(clientId);
    return pack != null && pack.sentByCurrentServer
        && pack.serverIds.stream().anyMatch(serverId -> !serverId.equals(clientId));
  }

  /**
   * Makes sure that the current server doesn't lose a pack when the client ID of the pack is used
   * for something else. This is rare, so it simply sends all packs of the server again with the IDs
   * the server uses. That keeps their order and avoids further conflicts between the IDs.
   */
  private void separateFromServer(UUID clientId) {
    this.packs.get(clientId).removeServerId(clientId);
    List<ClientPack> serverPacks =
        this.packs.values().stream().filter(pack -> pack.sentByCurrentServer).toList();
    serverPacks.forEach(this::removeFromClient);

    for (ClientPack pack : serverPacks) {
      ResourcePackInfo info = pack.info;
      boolean hasServerId = pack.serverIds.contains(info.getId());
      if (pack.loaded || !hasServerId) {
        // The server already knows that the pack is loaded, so it must not get the new response.
        // The proxy handles the responses to packs that don't come from a server.
        info = info.asBuilder()
            .setId(hasServerId ? info.getId() : pack.serverIds.iterator().next())
            .build();
      }
      this.handler.queueResourcePack(info);

      ClientPack sentAgain = this.packs.get(info.getId());
      sentAgain.serverIds.addAll(pack.serverIds);
      sentAgain.sentByCurrentServer = true;
      sentAgain.usedByPlugin = pack.usedByPlugin;
    }
  }

  /**
   * Called when a server uses an ID for a new pack. The pack that had the ID before is removed
   * unless the server also knows it by another ID.
   */
  private void releaseServerId(UUID serverId, @Nullable ClientPack newOwner) {
    for (ClientPack pack : List.copyOf(this.packs.values())) {
      if (pack != newOwner && pack.serverIds.contains(serverId)) {
        pack.removeServerId(serverId);
        if (pack.serverIds.isEmpty()) {
          removeFromClient(pack);
        }
      }
    }
  }

  private void requestRemoval(ClientPack pack) {
    if (!pack.canBeKept() || !settings().blockDuplicates()) {
      removeFromClient(pack);
      return;
    }
    pack.serverIds.clear();
    pack.sentByCurrentServer = false;
    pack.usedByPlugin = false;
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
    this.packs.remove(id);
    this.handler.remove(id);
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
    // Whether a plugin on the proxy sent the pack. Its ID is one of the server IDs then.
    private boolean usedByPlugin;
    private boolean loaded;
    private boolean removalRequested;

    private ClientPack(ResourcePackInfo info) {
      this.info = info;
      this.serverIds.add(info.getId());
      this.usedByPlugin = info.getOriginalOrigin() == ResourcePackInfo.Origin.PLUGIN_ON_PROXY;
      this.sentByCurrentServer = !this.usedByPlugin;
    }

    private void removeServerId(UUID serverId) {
      this.serverIds.remove(serverId);
      if (serverId.equals(this.info.getId())) {
        this.usedByPlugin = false;
      }
    }

    private boolean canBeKept() {
      return this.loaded && this.info.getHash() != null;
    }
  }
}
