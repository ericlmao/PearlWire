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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent.Status;
import com.velocitypowered.api.network.HandshakeIntent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.player.ResourcePackInfo;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.player.resourcepack.ResourcePackResponseBundle;
import com.velocitypowered.proxy.connection.player.resourcepack.VelocityResourcePackInfo;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ResourcePackHandler;
import com.velocitypowered.proxy.event.MockEventManager;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.RemoveResourcePackPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackRequestPacket;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.EventLoop;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pearlwire.proxy.config.PearlWireConfiguration;

class ResourcePackDeduplicatorTest {

  private static final String BASE = "a".repeat(40);
  private static final String BASE_OBFUSCATED_AGAIN = "b".repeat(40);
  private static final String BASE_ORIGINAL = "c".repeat(40);
  private static final String OVERLAY = "d".repeat(40);
  private static final String OTHER = "e".repeat(40);

  private final ObfuscatedPackRegistry registry = new ObfuscatedPackRegistry();
  private final VelocityServerConnection lobby = mock(VelocityServerConnection.class);
  private final VelocityServerConnection survival = mock(VelocityServerConnection.class);
  private final List<String> sentToClient = new ArrayList<>();
  private final EmbeddedChannel channel = new EmbeddedChannel();
  private MockEventManager eventManager;
  private VelocityServer server;
  private ConnectedPlayer player;
  private MinecraftConnection connection;
  private ResourcePackHandler handler;
  private ResourcePackDeduplicator deduplicator;

  @BeforeEach
  void setUp() {
    eventManager = new MockEventManager();
    server = mock(VelocityServer.class);
    when(server.getEventManager()).thenReturn(eventManager);
    when(server.getObfuscatedPackRegistry()).thenReturn(registry);
    configure(true, true);

    connection = mock(MinecraftConnection.class);
    when(connection.eventLoop()).thenReturn(channel.eventLoop());
    when(connection.getState()).thenReturn(StateRegistry.PLAY);
    doAnswer(invocation -> {
      Object packet = invocation.getArgument(0);
      if (packet instanceof ResourcePackRequestPacket request) {
        sentToClient.add("send " + request.getId());
      } else if (packet instanceof RemoveResourcePackPacket remove) {
        sentToClient.add("remove " + remove.getId());
      }
      return null;
    }).when(connection).write(any());

    player = mock(ConnectedPlayer.class);
    when(player.getConnection()).thenReturn(connection);
    createHandler(ProtocolVersion.MINECRAFT_1_20_3);
  }

  @AfterEach
  void tearDown() {
    channel.finishAndReleaseAll();
  }

  @Test
  void keepsPackThatNextServerRemovesAndSendsAgain() {
    load(lobby, pack("base", BASE));

    removeAll(survival);
    assertFalse(send(survival, pack("base", BASE)));

    waitForRemovalDelay();
    assertSentToClient();
    assertEquals(1, handler.getAppliedResourcePacks().size());
  }

  @Test
  void keepsPackWithDifferentObfuscation() {
    registry.register(BASE, BASE_ORIGINAL);
    registry.register(BASE_OBFUSCATED_AGAIN, BASE_ORIGINAL);
    load(lobby, pack("lobby", BASE));

    removeAll(survival);
    assertFalse(send(survival, pack("survival", BASE_OBFUSCATED_AGAIN)));

    waitForRemovalDelay();
    assertSentToClient();
  }

  @Test
  void removesPackByIdOfServerThatSentItAgain() {
    load(lobby, pack("lobby", BASE));
    send(survival, pack("survival", BASE));

    // The lobby's ID means nothing to the server the player is on now
    assertTrue(deduplicator.handleRemoval(id("lobby"), survival));
    waitForRemovalDelay();
    assertSentToClient();

    assertTrue(deduplicator.handleRemoval(id("survival"), survival));
    waitForRemovalDelay();
    assertSentToClient("remove " + id("lobby"));
    assertTrue(handler.getAppliedResourcePacks().isEmpty());
  }

  @Test
  void keepsPackUntilServerRemovedAllOfItsIds() {
    load(lobby, pack("lobby", BASE));
    send(survival, pack("first", BASE));
    send(survival, pack("second", BASE));

    deduplicator.handleRemoval(id("first"), survival);
    waitForRemovalDelay();
    assertSentToClient();

    deduplicator.handleRemoval(id("second"), survival);
    waitForRemovalDelay();
    assertSentToClient("remove " + id("lobby"));
  }

  @Test
  void replacesPackWhoseIdServerUsesForNewContent() {
    load(lobby, pack("lobby", BASE));
    send(survival, pack("survival", BASE));

    assertTrue(send(survival, pack("survival", OTHER)));
    assertSentToClient("remove " + id("lobby"), "send " + id("survival"));
  }

  @Test
  void removesOldPackBeforeItSendsDifferentOne() {
    load(lobby, pack("base", BASE));

    removeAll(survival);
    assertSentToClient();
    assertTrue(send(survival, pack("other", OTHER)));

    assertSentToClient("remove " + id("base"), "send " + id("other"));
    waitForRemovalDelay();
    assertSentToClient("remove " + id("base"), "send " + id("other"));
  }

  @Test
  void clientReplacesPackWithSameId() {
    load(lobby, pack("pack", BASE));

    removeAll(survival);
    assertTrue(send(survival, pack("pack", OTHER)));

    waitForRemovalDelay();
    assertSentToClient("send " + id("pack"));
  }

  @Test
  void removesPackThatIsNotSentAgain() {
    load(lobby, pack("base", BASE));

    removeAll(lobby);
    assertSentToClient();

    waitForRemovalDelay();
    assertSentToClient("remove " + id("base"));
    assertTrue(handler.getAppliedResourcePacks().isEmpty());
  }

  @Test
  void waitsUntilPlayerHasJoinedServer() {
    load(lobby, pack("base", BASE));
    when(connection.getState()).thenReturn(StateRegistry.CONFIG);

    removeAll(survival);
    waitForRemovalDelay();
    waitForRemovalDelay();
    assertSentToClient();

    when(connection.getState()).thenReturn(StateRegistry.PLAY);
    channel.advanceTimeBy(2, TimeUnit.SECONDS);
    channel.runPendingTasks();
    deduplicator.onServerJoin();
    channel.advanceTimeBy(2, TimeUnit.SECONDS);
    channel.runPendingTasks();
    assertSentToClient();

    waitForRemovalDelay();
    assertSentToClient("remove " + id("base"));
  }

  @Test
  void keepsPacksInSameOrder() {
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));

    removeAll(survival);
    assertFalse(send(survival, pack("base", BASE)));
    assertFalse(send(survival, pack("overlay", OVERLAY)));

    waitForRemovalDelay();
    assertSentToClient();
  }

  @Test
  void sendsOverlayAgainAboveNewPack() {
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));

    assertTrue(send(survival, pack("other", OTHER)));
    respond("other", Status.SUCCESSFUL);
    assertTrue(send(survival, pack("overlay", OVERLAY)));

    assertSentToClient("send " + id("other"), "remove " + id("overlay"), "send " + id("overlay"));
  }

  @Test
  void sendsPacksAgainInDifferentOrder() {
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));

    removeAll(survival);
    assertFalse(send(survival, pack("overlay", OVERLAY)));
    assertTrue(send(survival, pack("base", BASE)));

    waitForRemovalDelay();
    assertSentToClient("remove " + id("base"), "send " + id("base"));
  }

  @Test
  void ignoresRepeatedPacksOfSameServer() {
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));

    assertFalse(send(lobby, pack("base", BASE)));
    assertFalse(send(lobby, pack("overlay", OVERLAY)));
    assertSentToClient();
  }

  @Test
  void removesPackThatIsStillLoadingImmediately() {
    load(lobby, pack("base", BASE));
    send(lobby, pack("loading", OTHER));
    sentToClient.clear();

    removeAll(survival);
    assertSentToClient("remove " + id("loading"));
    assertTrue(send(survival, pack("loading", OTHER)));
  }

  @Test
  void sendsPackAgainThatClientFailedToLoad() {
    send(lobby, pack("base", BASE));
    respond("base", Status.FAILED_DOWNLOAD);

    assertTrue(send(survival, pack("base", BASE)));
  }

  @Test
  void leavesRemovalToVelocityWithoutLoadedPacks() {
    assertFalse(deduplicator.handleRemoval(null, survival));
    assertFalse(deduplicator.handleRemoval(id("unknown"), survival));
  }

  @Test
  void pluginCanSendRemovedPackAgain() {
    load(lobby, pack("base", BASE));
    removeAll(lobby);

    assertDoesNotThrow(() -> handler.checkAlreadyAppliedPack(ByteBufUtil.decodeHexDump(BASE)));
    handler.queueResourcePack(pluginPack("plugin", BASE));
    assertSentToClient("remove " + id("base"), "send " + id("plugin"));
  }

  @Test
  void hidesRemovedPackFromPlugins() {
    load(lobby, pack("base", BASE));
    removeAll(survival);
    assertTrue(handler.getAppliedResourcePacks().isEmpty());
    assertNull(handler.getFirstAppliedPack());

    send(survival, pack("base", BASE));
    assertEquals(1, handler.getAppliedResourcePacks().size());
    assertEquals(id("base"), handler.getFirstAppliedPack().getId());
  }

  @Test
  void keepsPackOfPluginThatServerAlsoUsed() {
    loadFromPlugin("plugin", BASE);
    assertFalse(send(survival, pack("survival", BASE)));

    deduplicator.handleRemoval(id("survival"), survival);
    waitForRemovalDelay();
    assertSentToClient();

    // The server's own copy belongs above the pack it sent in the meantime
    load(survival, pack("other", OTHER));
    assertTrue(send(survival, pack("survival", BASE)));
    assertSentToClient("send " + id("survival"));
  }

  @Test
  void removesPackOfPluginWithAllOthers() {
    loadFromPlugin("plugin", BASE);
    removeAll(survival);
    assertFalse(send(survival, pack("survival", BASE)));

    deduplicator.handleRemoval(id("survival"), survival);
    waitForRemovalDelay();
    assertSentToClient("remove " + id("plugin"));
  }

  @Test
  void sendsRemovedPackAgainAbovePackOfPlugin() {
    load(lobby, pack("base", BASE));
    loadFromPlugin("plugin", OTHER);

    deduplicator.handleRemoval(id("base"), survival);
    assertTrue(send(survival, pack("base", BASE)));
    assertSentToClient("remove " + id("base"), "send " + id("base"));
  }

  @Test
  void sendsPackAgainWhenServerNeedsItsId() {
    load(lobby, pack("first", BASE));
    send(survival, pack("second", BASE));
    // Not loaded yet when the server sends the next pack
    send(survival, pack("overlay", OVERLAY));
    sentToClient.clear();

    assertTrue(send(survival, pack("first", OTHER)));
    assertClientHas("second", "overlay", "first");

    respond("second", Status.SUCCESSFUL);
    respond("overlay", Status.SUCCESSFUL);
    sentToClient.clear();
    deduplicator.handleRemoval(id("second"), survival);
    deduplicator.handleRemoval(id("overlay"), survival);
    waitForRemovalDelay();
    assertSentToClient("remove " + id("second"), "remove " + id("overlay"));
  }

  @Test
  void keepsAllPacksWhenServerShiftsIds() {
    load(lobby, pack("0", BASE));
    load(lobby, pack("1", OVERLAY));
    load(lobby, pack("2", OTHER));

    assertFalse(send(survival, pack("0", OVERLAY)));
    assertFalse(send(survival, pack("1", OTHER)));
    assertTrue(send(survival, pack("2", "f".repeat(40))));
    assertClientHas("0", "1", "2");

    for (String name : List.of("0", "1", "2")) {
      respond(name, Status.SUCCESSFUL);
    }
    assertEquals(List.of(OVERLAY, OTHER, "f".repeat(40)), handler.getAppliedResourcePacks().stream()
        .map(pack -> ByteBufUtil.hexDump(pack.getHash())).sorted().toList());

    // The server can replace a pack that was sent again
    sentToClient.clear();
    assertTrue(send(survival, pack("1", BASE)));
    assertSentToClient("send " + id("1"));
  }

  @Test
  void keepsPackOfServerWhenPluginRemovesOrReplacesIt() {
    loadFromPlugin("plugin", BASE);
    send(survival, pack("survival", BASE));

    handler.remove(id("plugin"));
    channel.runPendingTasks();
    assertClientHas("survival");

    respond("survival", Status.SUCCESSFUL);
    sentToClient.clear();
    handler.queueResourcePack(pluginPack("survival", OTHER));
    assertSentToClient("send " + id("survival"));
  }

  @Test
  void keepsPackOfServerWhenPluginReplacesItsOwn() {
    loadFromPlugin("plugin", BASE);
    send(survival, pack("survival", BASE));

    handler.queueResourcePack(pluginPack("plugin", OTHER));
    assertClientHas("survival", "plugin");
  }

  @Test
  void removesKeptPackByIdAfterItWasDisabled() {
    load(lobby, pack("lobby", BASE));
    send(survival, pack("survival", BASE));
    configure(false, true);

    assertTrue(deduplicator.handleRemoval(id("survival"), survival));
    assertSentToClient("remove " + id("lobby"));
  }

  @Test
  void removesPackWhoseIdServerUsesForKeptContent() {
    load(lobby, pack("first", BASE));
    load(lobby, pack("second", OTHER));

    assertFalse(send(lobby, pack("second", BASE)));
    assertSentToClient("remove " + id("second"));

    deduplicator.handleRemoval(id("first"), lobby);
    deduplicator.handleRemoval(id("second"), lobby);
    waitForRemovalDelay();
    assertSentToClient("remove " + id("second"), "remove " + id("first"));
  }

  @Test
  void clearsUnknownPacksOfTransferredClient() {
    when(player.getHandshakeIntent()).thenReturn(HandshakeIntent.TRANSFER);
    createHandler(ProtocolVersion.MINECRAFT_1_20_5);
    load(lobby, pack("base", BASE));

    assertFalse(deduplicator.handleRemoval(null, survival));
    handler.clearAppliedResourcePacks();

    load(survival, pack("base", BASE));
    removeAll(lobby);
  }

  @Test
  void sendsPacksOfPluginsOnEventLoop() {
    load(lobby, pack("base", BASE));
    removeAll(survival);
    List<Runnable> tasks = new ArrayList<>();
    EventLoop eventLoop = mock(EventLoop.class);
    doAnswer(invocation -> tasks.add(invocation.getArgument(0))).when(eventLoop).execute(any());
    when(connection.eventLoop()).thenReturn(eventLoop);

    handler.queueResourcePack(pluginPack("plugin", OTHER));
    assertSentToClient();
    assertFalse(send(survival, pack("base", BASE)));

    when(eventLoop.inEventLoop()).thenReturn(true);
    tasks.forEach(Runnable::run);
    assertSentToClient("send " + id("plugin"));
  }

  @Test
  void pluginCanClearPacks() {
    load(lobby, pack("base", BASE));
    removeAll(lobby);
    handler.clearAppliedResourcePacks();

    assertTrue(send(lobby, pack("base", BASE)));
  }

  @Test
  void behavesLikeVelocityWhenDisabled() {
    configure(false, true);
    registry.register(BASE, BASE_ORIGINAL);
    registry.register(BASE_OBFUSCATED_AGAIN, BASE_ORIGINAL);
    load(lobby, pack("base", BASE));

    assertFalse(send(survival, pack("base", BASE)));
    assertFalse(deduplicator.handleRemoval(null, survival));
    assertTrue(send(survival, pack("obfuscated", BASE_OBFUSCATED_AGAIN)));
    sentToClient.clear();

    assertTrue(deduplicator.handleRemoval(id("base"), survival));
    assertSentToClient("remove " + id("base"));
  }

  @Test
  void comparesFilesOnlyWhenObfuscatedPacksAreNotMatched() {
    configure(true, false);
    registry.register(BASE, BASE_ORIGINAL);
    registry.register(BASE_OBFUSCATED_AGAIN, BASE_ORIGINAL);
    load(lobby, pack("base", BASE));

    assertFalse(send(survival, pack("base", BASE)));
    assertTrue(send(survival, pack("obfuscated", BASE_OBFUSCATED_AGAIN)));
  }

  @Test
  void matchesObfuscatedPackOfOldClient() {
    createHandler(ProtocolVersion.MINECRAFT_1_19_4);
    registry.register(BASE, BASE_ORIGINAL);
    registry.register(BASE_OBFUSCATED_AGAIN, BASE_ORIGINAL);
    handler.queueResourcePack(pack("base", BASE));
    respond("base", Status.SUCCESSFUL);

    assertTrue(deduplicator.keepsPack(pack("other", BASE_OBFUSCATED_AGAIN), survival));
    assertFalse(deduplicator.keepsPack(pack("other", OTHER), survival));
  }

  private void configure(boolean blockDuplicates, boolean matchObfuscated) {
    when(server.getPearlWireConfiguration()).thenReturn(new PearlWireConfiguration(
        new PearlWireConfiguration.ResourcePacks(blockDuplicates, matchObfuscated)));
  }

  private void createHandler(ProtocolVersion version) {
    when(player.getProtocolVersion()).thenReturn(version);
    handler = ResourcePackHandler.create(player, server);
    deduplicator = handler.getDeduplicator();
  }

  /** Sends a pack like the session handlers do, and returns whether the client received it. */
  private boolean send(VelocityServerConnection source, ResourcePackInfo pack) {
    if (deduplicator.keepsPack(pack, source)) {
      return false;
    }
    handler.queueResourcePack(pack);
    return true;
  }

  private void load(VelocityServerConnection source, ResourcePackInfo pack) {
    assertTrue(send(source, pack));
    respond(pack.getId(), Status.ACCEPTED);
    respond(pack.getId(), Status.SUCCESSFUL);
    sentToClient.clear();
  }

  private void loadFromPlugin(String name, String hash) {
    handler.queueResourcePack(pluginPack(name, hash));
    respond(name, Status.SUCCESSFUL);
    sentToClient.clear();
  }

  private void respond(String name, Status status) {
    respond(id(name), status);
  }

  private void respond(UUID id, Status status) {
    handler.onResourcePackResponse(new ResourcePackResponseBundle(id, "", status));
    channel.runPendingTasks();
  }

  private void removeAll(VelocityServerConnection source) {
    assertTrue(deduplicator.handleRemoval(null, source));
  }

  private void waitForRemovalDelay() {
    channel.advanceTimeBy(3, TimeUnit.SECONDS);
    channel.runPendingTasks();
  }

  /** Checks which packs of the last sends the client has, from the lowest to the highest. */
  private void assertClientHas(String... names) {
    List<String> packs = new ArrayList<>();
    for (String packet : sentToClient) {
      String packId = packet.substring(packet.indexOf(' ') + 1);
      packs.remove(packId);
      if (packet.startsWith("send ")) {
        packs.add(packId);
      }
    }
    assertEquals(Stream.of(names).map(name -> id(name).toString()).toList(), packs);
  }

  private void assertSentToClient(String... packets) {
    assertEquals(List.of(packets), sentToClient);
  }

  private static ResourcePackInfo pack(String name, String hash) {
    return pack(name, hash, ResourcePackInfo.Origin.DOWNSTREAM_SERVER);
  }

  private static ResourcePackInfo pack(String name, String hash, ResourcePackInfo.Origin origin) {
    return new VelocityResourcePackInfo.BuilderImpl("https://example.com/" + name)
        .setId(id(name))
        .setHash(ByteBufUtil.decodeHexDump(hash))
        .setOrigin(origin)
        .build();
  }

  private static ResourcePackInfo pluginPack(String name, String hash) {
    return pack(name, hash, ResourcePackInfo.Origin.PLUGIN_ON_PROXY);
  }

  private static UUID id(String name) {
    return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
  }
}
