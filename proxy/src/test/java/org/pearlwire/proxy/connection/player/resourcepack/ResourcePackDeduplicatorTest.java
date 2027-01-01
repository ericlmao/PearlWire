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
import static org.mockito.Mockito.withSettings;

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
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ModernResourcePackHandler;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ResourcePackHandler;
import com.velocitypowered.proxy.event.MockEventManager;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.RemoveResourcePackPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackRequestPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackResponsePacket;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.EventLoop;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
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
  private final EmbeddedChannel channel = new EmbeddedChannel();
  private final FakeClient client = new FakeClient();
  private final VelocityServer server =
      mock(VelocityServer.class, withSettings().stubOnly());
  private final ConnectedPlayer player =
      mock(ConnectedPlayer.class, withSettings().stubOnly());
  private final MinecraftConnection connection =
      mock(MinecraftConnection.class, withSettings().stubOnly());
  private ResourcePackHandler handler;
  private ResourcePackDeduplicator deduplicator;

  @BeforeEach
  void setUp() {
    MockEventManager eventManager = new MockEventManager();
    when(server.getEventManager()).thenReturn(eventManager);
    when(server.getObfuscatedPackRegistry()).thenReturn(registry);
    configure(true, true);

    when(connection.eventLoop()).thenReturn(channel.eventLoop());
    when(connection.getState()).thenReturn(StateRegistry.PLAY);
    doAnswer(invocation -> {
      client.receive(invocation.getArgument(0));
      return null;
    }).when(connection).write(any());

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

    removeAll();
    assertFalse(send(survival, pack("base", BASE)));

    waitForRemovalDelay();
    client.assertReceived();
    assertEquals(1, handler.getAppliedResourcePacks().size());
  }

  @Test
  void keepsPackWithDifferentObfuscation() {
    obfuscateBase();
    load(lobby, pack("lobby", BASE));

    removeAll();
    assertFalse(send(survival, pack("survival", BASE_OBFUSCATED_AGAIN)));

    waitForRemovalDelay();
    client.assertReceived();
  }

  @Test
  void removesPackByIdOfServerThatSentItAgain() {
    load(lobby, pack("lobby", BASE));
    removeAll();
    send(survival, pack("survival", BASE));

    // The lobby's ID means nothing to the server the player is on now
    remove("lobby");
    waitForRemovalDelay();
    client.assertReceived();

    remove("survival");
    waitForRemovalDelay();
    client.assertReceived("remove lobby");
    assertTrue(handler.getAppliedResourcePacks().isEmpty());
  }

  @Test
  void keepsPackUntilAllOfItsIdsAreRemoved() {
    load(lobby, pack("lobby", BASE));
    send(survival, pack("first", BASE));
    send(survival, pack("second", BASE));

    remove("first");
    remove("second");
    waitForRemovalDelay();
    client.assertReceived();

    remove("lobby");
    waitForRemovalDelay();
    client.assertReceived("remove lobby");
  }

  @Test
  void replacesPackWhoseIdServerUsesForNewContent() {
    load(lobby, pack("lobby", BASE));
    removeAll();
    send(survival, pack("survival", BASE));

    assertTrue(send(survival, pack("survival", OTHER)));
    client.assertReceived("remove lobby", "send survival");
  }

  @Test
  void removesPackWhoseIdServerUsesForKeptContent() {
    load(lobby, pack("first", BASE));
    load(lobby, pack("second", OTHER));

    assertFalse(send(lobby, pack("second", BASE)));
    waitForRemovalDelay();
    client.assertReceived("remove second");

    remove("first");
    waitForRemovalDelay();
    client.assertReceived("remove second");
    remove("second");
    waitForRemovalDelay();
    client.assertReceived("remove second", "remove first");
  }

  @Test
  void removesOldPackBeforeItSendsDifferentOne() {
    load(lobby, pack("base", BASE));

    removeAll();
    client.assertReceived();
    assertTrue(send(survival, pack("other", OTHER)));

    client.assertReceived("remove base", "send other");
    waitForRemovalDelay();
    client.assertReceived("remove base", "send other");
  }

  @Test
  void clientReplacesPackWithSameId() {
    load(lobby, pack("pack", BASE));

    removeAll();
    assertTrue(send(survival, pack("pack", OTHER)));

    waitForRemovalDelay();
    client.assertReceived("send pack");
  }

  @Test
  void removesPackThatIsNotSentAgain() {
    load(lobby, pack("base", BASE));

    removeAll();
    client.assertReceived();

    waitForRemovalDelay();
    client.assertReceived("remove base");
    assertTrue(handler.getAppliedResourcePacks().isEmpty());
  }

  @Test
  void waitsUntilPlayerHasJoinedServer() {
    load(lobby, pack("base", BASE));
    when(connection.getState()).thenReturn(StateRegistry.CONFIG);

    removeAll();
    waitForRemovalDelay();
    waitForRemovalDelay();
    client.assertReceived();

    when(connection.getState()).thenReturn(StateRegistry.PLAY);
    channel.advanceTimeBy(2, TimeUnit.SECONDS);
    channel.runPendingTasks();
    deduplicator.onServerJoin();
    channel.advanceTimeBy(2, TimeUnit.SECONDS);
    channel.runPendingTasks();
    client.assertReceived();

    waitForRemovalDelay();
    client.assertReceived("remove base");
  }

  @Test
  void keepsPacksInSameOrder() {
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));

    // Servers don't have to remove the packs first
    assertFalse(send(survival, pack("base", BASE)));
    assertFalse(send(survival, pack("overlay", OVERLAY)));
    removeAll();
    assertFalse(send(lobby, pack("base", BASE)));
    assertFalse(send(lobby, pack("overlay", OVERLAY)));

    waitForRemovalDelay();
    client.assertReceived();
  }

  @Test
  void sendsOverlayAgainAboveNewPack() {
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));

    load(survival, pack("other", OTHER));
    load(survival, pack("overlay", OVERLAY));

    client.assertHas(BASE, OTHER, OVERLAY);
  }

  @Test
  void sendsPacksAgainInDifferentOrder() {
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));

    removeAll();
    assertFalse(send(survival, pack("overlay", OVERLAY)));
    assertTrue(send(survival, pack("base", BASE)));

    waitForRemovalDelay();
    client.assertReceived("send base");
    client.assertHas(OVERLAY, BASE);
  }

  @Test
  void sendsRemovedPackAgainAboveRemainingPacks() {
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));

    remove("base");
    assertTrue(send(survival, pack("base", BASE)));
    client.assertHas(OVERLAY, BASE);
  }

  @Test
  void ignoresRepeatedPacksOfSameServer() {
    obfuscateBase();
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));

    assertFalse(send(lobby, pack("base", BASE)));
    assertFalse(send(lobby, pack("overlay", OVERLAY)));
    client.assertReceived();

    // Not the same file, so the server expects it above the overlay
    load(lobby, pack("base", BASE_OBFUSCATED_AGAIN));
    client.assertHas(OVERLAY, BASE_OBFUSCATED_AGAIN);

    // The client keeps the file it has, but only the server's own file matters
    assertFalse(send(lobby, pack("base", BASE)));
    load(lobby, pack("other", OTHER));
    assertFalse(send(lobby, pack("base", BASE)));
    load(lobby, pack("base", BASE_OBFUSCATED_AGAIN));
    client.assertHas(OVERLAY, OTHER, BASE_OBFUSCATED_AGAIN);
  }

  @Test
  void removesPackThatIsStillLoadingImmediately() {
    load(lobby, pack("base", BASE));
    send(lobby, pack("loading", OTHER));
    client.received.clear();

    removeAll();
    client.assertReceived("remove loading");
    assertTrue(send(survival, pack("loading", OTHER)));
  }

  @Test
  void sendsPackAgainThatClientFailedToLoad() {
    send(lobby, pack("base", BASE));
    respond("base", Status.FAILED_DOWNLOAD);

    assertTrue(send(survival, pack("base", BASE)));
    client.assertReceived("send base", "send base");
  }

  @Test
  void keepsOrderOfPacksWithSameId() {
    load(lobby, pack("base", BASE));
    send(lobby, pack("pack", OVERLAY));
    // Waits until the client has loaded the first one, even though it already has the content
    send(lobby, pack("pack", OTHER));
    assertTrue(send(lobby, pack("pack", BASE)));

    respond("pack", Status.SUCCESSFUL);
    respond("pack", Status.SUCCESSFUL);
    respond("pack", Status.SUCCESSFUL);
    client.assertHas(BASE, BASE);
    assertEquals(Map.of(id("base"), BASE, id("pack"), BASE), appliedPacks());
  }

  @Test
  void passesOnRemovalOfUnknownPacks() {
    removeAll();
    remove("unknown");
    assertEquals(List.of("remove null", "remove " + id("unknown")), client.received);
  }

  @Test
  void pluginCanSendRemovedPackAgain() {
    load(lobby, pack("base", BASE));
    removeAll();

    assertDoesNotThrow(() -> handler.checkAlreadyAppliedPack(ByteBufUtil.decodeHexDump(BASE)));
    handler.queueResourcePack(pluginPack("plugin", BASE));
    client.assertReceived("remove base", "send plugin");
  }

  @Test
  void pluginsSeePacksWithIdsOfServer() {
    load(lobby, pack("lobby", BASE));
    removeAll();
    assertTrue(handler.getAppliedResourcePacks().isEmpty());
    assertNull(handler.getFirstAppliedPack());

    send(survival, pack("survival", BASE));
    assertEquals(Map.of(id("survival"), BASE), appliedPacks());

    removeByPlugin("survival");
    client.assertReceived("remove lobby");
    assertTrue(handler.getAppliedResourcePacks().isEmpty());
  }

  @Test
  void keepsPackOfPluginThatServerAlsoUsed() {
    loadFromPlugin("plugin", BASE);
    assertFalse(send(survival, pack("survival", BASE)));

    remove("survival");
    waitForRemovalDelay();
    client.assertReceived();

    // The server's own copy belongs above the pack it sent in the meantime
    load(survival, pack("other", OTHER));
    assertTrue(send(survival, pack("survival", BASE)));
    client.assertHas(BASE, OTHER, BASE);
  }

  @Test
  void keepsPackOfServerThatPluginAlsoUsed() {
    loadFromPlugin("plugin", BASE);
    send(survival, pack("survival", BASE));

    removeByPlugin("plugin");
    waitForRemovalDelay();
    client.assertReceived();

    loadFromPlugin("plugin", OTHER);
    client.assertHas(BASE, OTHER);
    assertEquals(Map.of(id("survival"), BASE, id("plugin"), OTHER), appliedPacks());

    remove("survival");
    waitForRemovalDelay();
    client.assertHas(OTHER);
  }

  @Test
  void removesPackOfPluginImmediately() {
    load(lobby, pack("base", BASE));
    loadFromPlugin("plugin", OTHER);
    removeAll();
    loadFromPlugin("plugin", OTHER);
    remove("plugin");
    client.assertReceived();

    load(lobby, pack("base", BASE));
    loadFromPlugin("plugin", OTHER);
    remove("base");
    removeByPlugin("plugin");
    client.assertReceived("remove plugin");
    assertFalse(send(survival, pack("base", BASE)));
  }

  @Test
  void usesNewIdWhenClientKnowsKeptPackByIt() {
    load(lobby, pack("first", BASE));
    loadFromPlugin("plugin", OVERLAY);
    send(survival, pack("second", BASE));
    remove("first");

    assertTrue(send(survival, pack("first", OTHER)));
    client.assertReceived("send first");
    client.assertHas(BASE, OVERLAY, OTHER);
    assertFalse(client.packs.keySet().stream().toList().getLast().equals(id("first")));

    // The server only sees its own IDs
    assertEquals(id("first"), respond("first", Status.ACCEPTED));
    assertEquals(id("first"), respond("first", Status.SUCCESSFUL));
    assertEquals(Map.of(id("first"), OTHER, id("second"), BASE, id("plugin"), OVERLAY),
        appliedPacks());

    remove("second");
    remove("first");
    waitForRemovalDelay();
    client.assertHas(OVERLAY);
  }

  @Test
  void keepsAllPacksWhenServerShiftsIds() {
    load(lobby, pack("0", BASE));
    load(lobby, pack("1", OVERLAY));
    load(lobby, pack("2", OTHER));

    removeAll();
    assertFalse(send(survival, pack("0", OVERLAY)));
    assertFalse(send(survival, pack("1", OTHER)));
    assertTrue(send(survival, pack("2", BASE)));
    client.assertReceived("remove 0", "send 2");
    client.assertHas(OVERLAY, OTHER, BASE);
  }

  @Test
  void translatesRepeatedResponses() {
    load(lobby, pack("lobby", BASE));
    removeAll();
    // The client reports all loaded packs again when it loads another one
    assertNull(respond("lobby", Status.SUCCESSFUL));

    send(survival, pack("survival", BASE));
    assertEquals(id("survival"), respond("lobby", Status.SUCCESSFUL));
  }

  @Test
  void clearsUnknownPacksOfTransferredClient() {
    when(player.getHandshakeIntent()).thenReturn(HandshakeIntent.TRANSFER);
    createHandler(ProtocolVersion.MINECRAFT_1_20_5);
    load(lobby, pack("base", BASE));

    removeAll();
    client.assertReceived("remove null");

    load(survival, pack("base", BASE));
    removeAll();
    client.assertReceived();
  }

  @Test
  void handlesPacksOfPluginsInOrder() {
    List<Runnable> tasks = new ArrayList<>();
    EventLoop eventLoop = mock(EventLoop.class);
    doAnswer(invocation -> tasks.add(invocation.getArgument(0))).when(eventLoop).execute(any());
    when(connection.eventLoop()).thenReturn(eventLoop);

    handler.queueResourcePack(pluginPack("plugin", OTHER));
    clearByPlugin();
    handler.queueResourcePack(pluginPack("plugin", BASE));
    client.assertReceived();

    when(eventLoop.inEventLoop()).thenReturn(true);
    tasks.forEach(Runnable::run);
    client.assertReceived("send plugin", "remove null", "send plugin");
    client.assertHas(BASE);
  }

  @Test
  void pluginCanClearPacks() {
    load(lobby, pack("base", BASE));
    removeAll();
    clearByPlugin();

    client.assertReceived("remove null");
    assertTrue(send(lobby, pack("base", BASE)));
  }

  @Test
  void behavesLikeVelocityWhenDisabled() {
    configure(false, true);
    obfuscateBase();
    load(lobby, pack("base", BASE));

    assertFalse(send(survival, pack("base", BASE)));
    load(survival, pack("obfuscated", BASE_OBFUSCATED_AGAIN));
    remove("base");
    client.assertReceived("remove base");
    removeAll();
    client.assertReceived("remove base", "remove null");
  }

  @Test
  void removesKeptPackAfterItWasDisabled() {
    load(lobby, pack("lobby", BASE));
    removeAll();
    send(survival, pack("survival", BASE));
    configure(false, true);

    remove("survival");
    client.assertReceived("remove lobby");
  }

  @Test
  void comparesFilesOnlyWhenObfuscatedPacksAreNotMatched() {
    configure(true, false);
    obfuscateBase();
    load(lobby, pack("base", BASE));

    assertFalse(send(survival, pack("base", BASE)));
    assertTrue(send(survival, pack("obfuscated", BASE_OBFUSCATED_AGAIN)));
  }

  @Test
  void matchesObfuscatedPackOfOldClient() {
    createHandler(ProtocolVersion.MINECRAFT_1_19_4);
    obfuscateBase();
    handler.queueResourcePack(pack("base", BASE));
    respond("base", Status.SUCCESSFUL);

    assertFalse(send(survival, pack("other", BASE_OBFUSCATED_AGAIN)));
    assertTrue(send(survival, pack("other", OTHER)));

    // The client only has one pack, so it will lose the first one
    assertTrue(send(survival, pack("obfuscated", BASE_OBFUSCATED_AGAIN)));
    respond("other", Status.SUCCESSFUL);
    client.assertReceived("send base", "send other", "send obfuscated");
  }

  @ParameterizedTest
  @EnumSource(value = Status.class, names = {"ACCEPTED", "DOWNLOADED", "SUCCESSFUL"})
  void removesPackThatWasForgottenBecauseOfLateResponse(Status status) {
    load(lobby, pack("base", BASE));
    send(lobby, pack("pack", OVERLAY));
    removeAll();
    send(survival, pack("pack", OTHER));
    // The client failed to load the overlay before it received the other pack
    ResourcePackResponsePacket late =
        new ResourcePackResponsePacket(id("pack"), "", Status.FAILED_DOWNLOAD);
    assertTrue(deduplicator.onResponse(late));
    respond("pack", status);
    load(survival, pack("base", BASE));

    removeAll();
    client.assertHas();
  }

  @Test
  void removesPacksBeforeTransfer() {
    load(lobby, pack("base", BASE));
    load(lobby, pack("overlay", OVERLAY));
    remove("base");

    deduplicator.beforeTransfer();
    client.assertHas(OVERLAY);
  }

  /**
   * Compares the client with one that receives every packet, after random packets of servers that
   * remove all packs first, and of plugins.
   */
  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void clientEndsWithSamePacksInSameOrder(int seed) {
    Random random = new Random(seed);
    for (int run = 0; run < 250; run++) {
      reset();
      Map<UUID, String> expected = new LinkedHashMap<>();
      VelocityServerConnection current = lobby;
      List<String> steps = new ArrayList<>();
      for (int step = 0; step < 25; step++) {
        String name = "pack" + random.nextInt(4);
        switch (random.nextInt(10)) {
          case 0, 1 -> {
            steps.add("switch");
            current = current == lobby ? survival : lobby;
            removeAll();
            expected.clear();
          }
          case 2 -> {
            steps.add("remove " + name);
            remove(name);
            expected.remove(id(name));
          }
          case 3 -> {
            String hash = "f".repeat(39) + random.nextInt(2);
            steps.add("plugin " + name + " " + hash);
            handler.queueResourcePack(pluginPack(name, hash));
            respond(name, Status.SUCCESSFUL);
            expected.remove(id(name));
            expected.put(id(name), hash);
          }
          case 4 -> {
            steps.add("plugin remove " + name);
            removeByPlugin(name);
            expected.remove(id(name));
          }
          default -> {
            String hash = List.of(BASE, BASE_OBFUSCATED_AGAIN, OVERLAY, OTHER)
                .get(random.nextInt(4));
            if (expected.containsValue(hash)
                && !content(List.copyOf(expected.values()).getLast()).equals(content(hash))) {
              // Velocity doesn't move a pack to the top if the server sends the same file twice
              continue;
            }
            steps.add("server " + name + " " + hash);
            if (send(current, pack(name, hash))) {
              respond(name, Status.SUCCESSFUL);
            }
            expected.remove(id(name));
            expected.put(id(name), hash);
          }
        }
        if (random.nextInt(4) == 0) {
          steps.add("wait");
          waitForRemovalDelay();
        }
        assertEquals(expected, appliedPacks(), steps::toString);
      }
      waitForRemovalDelay();
      assertEquals(visibleContent(expected.values()), visibleContent(client.packs.values()),
          steps::toString);
    }
  }

  /**
   * Checks that the proxy and the client agree about the packs when the client takes some time to
   * load them or fails.
   */
  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void knowsPacksOfSlowClient(int seed) {
    Random random = new Random(seed);
    for (int run = 0; run < 250; run++) {
      reset();
      Map<UUID, String> expected = new HashMap<>();
      VelocityServerConnection current = lobby;
      List<String> steps = new ArrayList<>();
      for (int step = 0; step < 40; step++) {
        String name = "pack" + random.nextInt(4);
        switch (random.nextInt(14)) {
          case 0 -> {
            steps.add("switch");
            current = current == lobby ? survival : lobby;
            removeAll();
            expected.clear();
          }
          case 1 -> {
            steps.add("remove " + name);
            remove(name);
            expected.remove(id(name));
          }
          case 2 -> {
            // Servers don't have to remove the packs of the previous one
            steps.add("switch without removal");
            current = current == lobby ? survival : lobby;
          }
          case 3, 4, 5, 6 -> {
            String hash = List.of(BASE, BASE_OBFUSCATED_AGAIN, OVERLAY, OTHER)
                .get(random.nextInt(4));
            steps.add("server " + name + " " + hash);
            send(current, pack(name, hash));
            expected.put(id(name), hash);
          }
          case 7 -> {
            steps.add("wait");
            waitForRemovalDelay();
          }
          case 8 -> {
            String hash = "f".repeat(39) + random.nextInt(2);
            steps.add("plugin " + name + " " + hash);
            handler.queueResourcePack(pluginPack(name, hash));
            expected.put(id(name), hash);
          }
          case 9 -> {
            steps.add("plugin removes all");
            clearByPlugin();
            expected.clear();
          }
          default -> respondToRandomPack(random, expected, steps);
        }
      }
      while (!client.loading.isEmpty()) {
        respondToRandomPack(random, expected, steps);
      }
      waitForRemovalDelay();
      assertEquals(expected, appliedPacks(), steps::toString);
      assertEquals(Set.copyOf(visibleContent(expected.values())),
          Set.copyOf(visibleContent(client.packs.values())), steps::toString);
    }
  }

  private void respondToRandomPack(Random random, Map<UUID, String> expected,
      List<String> steps) {
    if (client.loading.isEmpty()) {
      return;
    }
    UUID clientId = client.loading.get(random.nextInt(client.loading.size()));
    Status status = random.nextInt(4) == 0 ? Status.FAILED_DOWNLOAD : Status.SUCCESSFUL;
    UUID id = respond(clientId, status);
    steps.add("respond " + id + " " + status);
    if (status == Status.FAILED_DOWNLOAD
        && !((ModernResourcePackHandler) handler).isWaitingForResponse(id)) {
      expected.remove(id);
    }
  }

  /** Returns the content of packs from the highest to the lowest, without repetitions. */
  private static List<String> visibleContent(Iterable<String> hashes) {
    List<String> content = new ArrayList<>();
    hashes.forEach(hash -> content.addFirst(content(hash)));
    return content.stream().distinct().toList();
  }

  private static String content(String hash) {
    return hash.equals(BASE_OBFUSCATED_AGAIN) ? BASE : hash;
  }

  private void reset() {
    obfuscateBase();
    client.clear();
    createHandler(ProtocolVersion.MINECRAFT_1_20_3);
  }

  private void obfuscateBase() {
    registry.register(BASE, BASE_ORIGINAL);
    registry.register(BASE_OBFUSCATED_AGAIN, BASE_ORIGINAL);
  }

  private void configure(boolean blockDuplicates, boolean matchObfuscated) {
    PearlWireConfiguration configuration = mock(PearlWireConfiguration.class);
    when(configuration.resourcePacks()).thenReturn(
        new PearlWireConfiguration.ResourcePacks(blockDuplicates, matchObfuscated));
    when(server.getPearlWireConfiguration()).thenReturn(configuration);
  }

  private void createHandler(ProtocolVersion version) {
    when(player.getProtocolVersion()).thenReturn(version);
    handler = ResourcePackHandler.create(player, server);
    deduplicator = handler.getDeduplicator();
  }

  /** Sends a pack like the session handlers do, and returns whether the client doesn't have it. */
  private boolean send(VelocityServerConnection source, ResourcePackInfo pack) {
    if (deduplicator.keepsPack(pack, source)) {
      return false;
    }
    handler.queueResourcePack(pack);
    return true;
  }

  private void load(VelocityServerConnection source, ResourcePackInfo pack) {
    assertTrue(send(source, pack));
    finishLoading(pack);
  }

  private void loadFromPlugin(String name, String hash) {
    ResourcePackInfo pack = pluginPack(name, hash);
    handler.queueResourcePack(pack);
    finishLoading(pack);
  }

  private void finishLoading(ResourcePackInfo pack) {
    String name = FakeClient.name(pack.getUrl());
    assertEquals(pack.getId(), respond(name, Status.ACCEPTED));
    assertEquals(pack.getId(), respond(name, Status.SUCCESSFUL));
    client.received.clear();
  }

  private UUID respond(String name, Status status) {
    return respond(client.ids.get(name), status);
  }

  /** Handles a response of the client, and returns the ID the servers and plugins see. */
  private UUID respond(UUID clientId, Status status) {
    if (!status.isIntermediate()) {
      client.loading.remove(clientId);
      if (status != Status.SUCCESSFUL) {
        client.packs.remove(clientId);
      }
    }
    ResourcePackResponsePacket response = new ResourcePackResponsePacket(clientId, "", status);
    if (!deduplicator.onResponse(response)) {
      return null;
    }
    handler.onResourcePackResponse(
        new ResourcePackResponseBundle(response.getId(), "", response.getStatus()));
    channel.runPendingTasks();
    return response.getId();
  }

  private void removeAll() {
    handler.clearAppliedResourcePacks();
    deduplicator.removeForServer(null);
  }

  private void remove(String name) {
    handler.remove(id(name));
    deduplicator.removeForServer(id(name));
  }

  private void clearByPlugin() {
    deduplicator.remove(null);
    handler.clearAppliedResourcePacks();
  }

  private void removeByPlugin(String name) {
    if (handler.remove(id(name))) {
      deduplicator.remove(id(name));
    }
  }

  private void waitForRemovalDelay() {
    channel.advanceTimeBy(3, TimeUnit.SECONDS);
    channel.runPendingTasks();
  }

  private Map<UUID, String> appliedPacks() {
    return handler.getAppliedResourcePacks().stream().collect(Collectors.toMap(
        ResourcePackInfo::getId, pack -> ByteBufUtil.hexDump(pack.getHash())));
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

  /** Manages packs like the client does. */
  private static final class FakeClient {

    private final List<String> received = new ArrayList<>();
    private final Map<String, UUID> ids = new HashMap<>();
    // The hashes of the packs from the lowest to the highest priority
    private final Map<UUID, String> packs = new LinkedHashMap<>();
    private final List<UUID> loading = new ArrayList<>();

    private void receive(Object packet) {
      if (packet instanceof ResourcePackRequestPacket request) {
        String name = name(request.getUrl());
        received.add("send " + name);
        ids.values().remove(request.getId());
        ids.put(name, request.getId());
        packs.remove(request.getId());
        packs.put(request.getId(), request.getHash());
        loading.remove(request.getId());
        loading.add(request.getId());
      } else if (packet instanceof RemoveResourcePackPacket remove) {
        UUID id = remove.getId();
        received.add("remove " + ids.entrySet().stream()
            .filter(entry -> entry.getValue().equals(id))
            .map(Map.Entry::getKey)
            .findFirst().orElse(String.valueOf(id)));
        if (id == null) {
          packs.clear();
          loading.clear();
        } else {
          packs.remove(id);
          loading.remove(id);
        }
      }
    }

    private void clear() {
      received.clear();
      ids.clear();
      packs.clear();
      loading.clear();
    }

    private void assertReceived(String... packets) {
      assertEquals(List.of(packets), received);
    }

    private void assertHas(String... hashes) {
      assertEquals(List.of(hashes), List.copyOf(packs.values()));
    }

    private static String name(String url) {
      return url.substring(url.lastIndexOf('/') + 1);
    }
  }
}
