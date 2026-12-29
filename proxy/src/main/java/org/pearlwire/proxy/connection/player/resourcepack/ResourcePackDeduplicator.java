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
import com.velocitypowered.api.proxy.player.ResourcePackInfo;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ModernResourcePackHandler;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ResourcePackHandler;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.RemoveResourcePackPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackRequestPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackResponsePacket;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.ScheduledFuture;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * <p>All packets about packs go through this class, because the client may know a pack by another
 * ID than the server it is on. The rest of the proxy only sees the IDs that servers and plugins
 * use.</p>
 *
 * <p>The client applies packs in the order in which it receives them, so later packs override
 * earlier ones. A pack is only kept if that doesn't change the order of the packs that the server
 * sends. Packs of plugins and of the previous server keep their place if the new server didn't
 * remove them.</p>
 */
public final class ResourcePackDeduplicator {

  private static final int REMOVAL_DELAY_SECONDS = 3;

  private final ConnectedPlayer player;
  private final VelocityServer server;
  private final ResourcePackHandler handler;
  // Only for clients that support multiple packs. The state below is only used for them, and only
  // on the event loop.
  private final @Nullable ModernResourcePackHandler modernHandler;

  // The packs of the client, from the lowest to the highest priority
  private final List<ClientPack> clientPacks = new ArrayList<>();
  // What the client would have if every packet was passed on, by the IDs that servers and plugins
  // use. Packs of the client that are not in here will be removed.
  private final Map<UUID, ExpectedPack> expectedPacks = new LinkedHashMap<>();
  private @Nullable VelocityServerConnection currentServer;
  private @Nullable ScheduledFuture<?> removalTask;
  // Whether the client may have packs that are not in the list, for example because it was
  // transferred from another proxy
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
    this.modernHandler = handler instanceof ModernResourcePackHandler modern ? modern : null;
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
  public boolean keepsPack(ResourcePackInfo pack, VelocityServerConnection connection) {
    setCurrentServer(connection);
    if (!settings().blockDuplicates()) {
      return this.handler.hasPackAppliedByHash(pack.getHash());
    }
    if (this.handler.isWaitingForResponse(pack.getId())) {
      return false;
    }
    if (this.modernHandler == null) {
      return this.handler.getAppliedResourcePacks().stream()
          .anyMatch(applied -> isSameContent(applied.getHash(), pack.getHash()));
    }

    ClientPack duplicate = findDuplicate(pack);
    if (duplicate == null || isInWrongPlace(duplicate, pack)) {
      return false;
    }
    ExpectedPack replaced = this.expectedPacks.put(pack.getId(),
        new ExpectedPack(duplicate, pack.getHash(), Sender.CURRENT_SERVER));
    if (replaced != null) {
      removeIfUnused(replaced.pack(), true);
    }
    this.modernHandler.addAppliedPack(pack);
    return true;
  }

  /**
   * Sends a pack to the client.
   *
   * @param pack the pack
   * @param request the packet to send
   */
  public void send(ResourcePackInfo pack, ResourcePackRequestPacket request) {
    if (this.modernHandler == null) {
      this.player.getConnection().write(request);
      return;
    }
    runInEventLoop(() -> {
      request.setId(addToClient(pack));
      this.player.getConnection().write(request);
    });
  }

  /**
   * Removes a pack that a plugin doesn't want the client to have anymore.
   *
   * @param id the ID of the pack, {@code null} to remove all packs
   */
  public void remove(@Nullable UUID id) {
    runInEventLoop(() -> removeExpected(id, false));
  }

  /**
   * Removes a pack for a server. The client keeps it for a moment if the server may send it again.
   *
   * @param id the ID of the pack, {@code null} to remove all packs
   */
  public void removeForServer(@Nullable UUID id) {
    runInEventLoop(() -> removeExpected(id, settings().blockDuplicates()));
  }

  /**
   * Handles the response of the client to a pack, and changes the ID in the packet to the one that
   * the server or plugin uses.
   *
   * @param response the response
   * @return {@code false} if the response must be ignored, because the pack was removed
   */
  public boolean onResponse(ResourcePackResponsePacket response) {
    if (this.modernHandler == null) {
      return true;
    }
    ClientPack pack = findByClientId(response.getId());
    if (pack == null) {
      // A late response to a pack that had the same ID can make this class forget the new one
      this.mayHaveUnknownPacks |= response.getStatus().isIntermediate()
          || response.getStatus() == PlayerResourcePackStatusEvent.Status.SUCCESSFUL;
      return true;
    }
    UUID expectedId = this.expectedPacks.entrySet().stream()
        .filter(expected -> expected.getValue().pack() == pack)
        .map(Map.Entry::getKey)
        .findFirst().orElse(null);

    if (response.getStatus() == PlayerResourcePackStatusEvent.Status.SUCCESSFUL) {
      pack.loaded = true;
    } else if (!response.getStatus().isIntermediate()) {
      this.clientPacks.remove(pack);
      this.expectedPacks.values().removeIf(expected -> expected.pack() == pack);
    }
    if (expectedId == null) {
      // The client reports loaded packs again when it loads another one
      return false;
    }
    response.setId(expectedId);
    return true;
  }

  /**
   * Restarts the time in which a server can send removed packs again, because the player just
   * finished joining it.
   */
  public void onServerJoin() {
    if (!this.clientPacks.stream().allMatch(this::isExpected)) {
      scheduleRemoval();
    }
  }

  /**
   * Removes the packs that wait for their removal, because the client takes all others with it when
   * it is transferred to another proxy.
   */
  public void beforeTransfer() {
    runInEventLoop(() -> removeUnusedPacks(false));
  }

  private void setCurrentServer(VelocityServerConnection connection) {
    if (this.currentServer != connection) {
      this.currentServer = connection;
      this.expectedPacks.replaceAll((id, expected) -> expected.sender() == Sender.CURRENT_SERVER
          ? new ExpectedPack(expected.pack(), expected.hash(), Sender.PREVIOUS_SERVER)
          : expected);
    }
  }

  private @Nullable ClientPack findDuplicate(ResourcePackInfo pack) {
    return this.clientPacks.reversed().stream()
        .filter(candidate -> candidate.loaded && isSameContent(candidate.hash, pack.getHash()))
        .findFirst().orElse(null);
  }

  /**
   * Checks if a pack of the client is below others that it would override if the server's pack was
   * sent.
   */
  private boolean isInWrongPlace(ClientPack duplicate, ResourcePackInfo pack) {
    List<ExpectedPack> sentByCurrentServer = this.expectedPacks.values().stream()
        .filter(expected -> expected.pack() == duplicate
            && expected.sender() == Sender.CURRENT_SERVER)
        .toList();
    if (sentByCurrentServer.stream()
        .anyMatch(expected -> Arrays.equals(expected.hash(), pack.getHash()))) {
      // Velocity also ignores it when a server sends the same file twice
      return false;
    }

    // If only others sent the pack so far, it may stay below their packs
    boolean belongsOnTop = !sentByCurrentServer.isEmpty() || !isExpected(duplicate);
    List<ClientPack> packsAbove = this.clientPacks.subList(
        this.clientPacks.indexOf(duplicate) + 1, this.clientPacks.size());
    return this.expectedPacks.entrySet().stream()
        .filter(expected -> !expected.getKey().equals(pack.getId()))
        .map(Map.Entry::getValue)
        .filter(expected -> packsAbove.contains(expected.pack()))
        .anyMatch(expected -> belongsOnTop || expected.sender() == Sender.CURRENT_SERVER);
  }

  /**
   * Adds a pack that is about to be sent.
   *
   * @return the ID to send it with
   */
  private UUID addToClient(ResourcePackInfo pack) {
    this.expectedPacks.remove(pack.getId());
    // The client replaces the pack with the same ID by itself
    this.clientPacks.removeIf(
        replaced -> replaced.clientId.equals(pack.getId()) && !isExpected(replaced));
    // The removed packs would be below the new one, which is not what the server would expect if it
    // sent them again
    removeUnusedPacks(false);

    // The client may know a pack by this ID that the server knows by another one
    UUID clientId = findByClientId(pack.getId()) == null ? pack.getId() : UUID.randomUUID();
    ClientPack added = new ClientPack(clientId, pack.getHash());
    this.clientPacks.add(added);
    this.expectedPacks.put(pack.getId(), new ExpectedPack(added, pack.getHash(),
        pack.getOriginalOrigin() == ResourcePackInfo.Origin.PLUGIN_ON_PROXY
            ? Sender.PLUGIN : Sender.CURRENT_SERVER));
    return clientId;
  }

  private void removeExpected(@Nullable UUID id, boolean mayBeSentAgain) {
    if (id != null) {
      ExpectedPack removed = this.expectedPacks.remove(id);
      if (removed != null) {
        removeIfUnused(removed.pack(), mayBeSentAgain);
      } else if (findByClientId(id) == null) {
        this.player.getConnection().write(new RemoveResourcePackPacket(id));
      }
      return;
    }

    this.expectedPacks.clear();
    if (mayBeSentAgain && !this.mayHaveUnknownPacks
        && this.clientPacks.stream().anyMatch(ClientPack::canBeKept)) {
      removeUnusedPacks(true);
      return;
    }
    this.clientPacks.clear();
    this.mayHaveUnknownPacks = false;
    this.player.getConnection().write(new RemoveResourcePackPacket());
  }

  private void removeUnusedPacks(boolean mayBeSentAgain) {
    List.copyOf(this.clientPacks).forEach(pack -> removeIfUnused(pack, mayBeSentAgain));
  }

  private void removeIfUnused(ClientPack pack, boolean mayBeSentAgain) {
    if (isExpected(pack)) {
      return;
    }
    if (mayBeSentAgain && pack.canBeKept()) {
      scheduleRemoval();
      return;
    }
    this.clientPacks.remove(pack);
    this.player.getConnection().write(new RemoveResourcePackPacket(pack.clientId));
  }

  private void scheduleRemoval() {
    if (this.removalTask != null) {
      this.removalTask.cancel(false);
    }
    this.removalTask = this.player.getConnection().eventLoop()
        .schedule(this::onRemovalDelayOver, REMOVAL_DELAY_SECONDS, TimeUnit.SECONDS);
  }

  private void onRemovalDelayOver() {
    if (this.player.getConnection().isClosed()) {
      return;
    }
    if (this.player.getConnectionInFlight() != null
        || this.player.getConnection().getState() != StateRegistry.PLAY) {
      // The player is still joining a server, which may send the packs later
      onServerJoin();
      return;
    }
    removeUnusedPacks(false);
  }

  private void runInEventLoop(Runnable task) {
    // Plugins may use any thread. The packets must arrive in the order of the changes.
    EventLoop eventLoop = this.player.getConnection().eventLoop();
    if (eventLoop.inEventLoop()) {
      task.run();
    } else {
      eventLoop.execute(task);
    }
  }

  private @Nullable ClientPack findByClientId(UUID clientId) {
    return this.clientPacks.stream()
        .filter(pack -> pack.clientId.equals(clientId))
        .findFirst().orElse(null);
  }

  private boolean isExpected(ClientPack pack) {
    return this.expectedPacks.values().stream().anyMatch(expected -> expected.pack() == pack);
  }

  private boolean isSameContent(byte @Nullable [] first, byte @Nullable [] second) {
    if (settings().usesObfuscatedHashes()) {
      return this.server.getObfuscatedPackRegistry().isSameContent(first, second);
    }
    return first != null && Arrays.equals(first, second);
  }

  private PearlWireConfiguration.ResourcePacks settings() {
    return this.server.getPearlWireConfiguration().resourcePacks();
  }

  private enum Sender {
    CURRENT_SERVER,
    PREVIOUS_SERVER,
    PLUGIN
  }

  /**
   * A pack that a server or plugin expects the client to have. If it is obfuscated, its hash may
   * differ from the one of the client's pack.
   */
  private record ExpectedPack(ClientPack pack, byte @Nullable [] hash, Sender sender) {
  }

  /**
   * A pack that was sent to the client.
   */
  private static final class ClientPack {

    private final UUID clientId;
    private final byte @Nullable [] hash;
    private boolean loaded;

    private ClientPack(UUID clientId, byte @Nullable [] hash) {
      this.clientId = clientId;
      this.hash = hash;
    }

    private boolean canBeKept() {
      return this.loaded && this.hash != null;
    }
  }
}
