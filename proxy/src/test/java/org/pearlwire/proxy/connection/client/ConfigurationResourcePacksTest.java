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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent.Status;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ClientConfigSessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ResourcePackHandler;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.netty.MinecraftEncoder;
import com.velocitypowered.proxy.protocol.packet.RemoveResourcePackPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackRequestPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackResponsePacket;
import com.velocitypowered.proxy.protocol.packet.config.FinishedUpdatePacket;
import com.velocitypowered.proxy.protocol.packet.config.KnownPacksPacket;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.pearlwire.api.event.player.configuration.PlayerConfigurationResourcePackEvent;
import org.pearlwire.proxy.config.PearlWireConfiguration;
import org.pearlwire.proxy.connection.player.resourcepack.ObfuscatedPackRegistry;

class ConfigurationResourcePacksTest {

  private static final ResourcePackInfo FIRST = pack(1);
  private static final ResourcePackInfo SECOND = pack(2);

  private final EmbeddedChannel channel =
      new EmbeddedChannel(new MinecraftEncoder(ProtocolUtils.Direction.CLIENTBOUND));
  private final VelocityServer server = mock(VelocityServer.class, RETURNS_DEEP_STUBS);
  private final ConnectedPlayer player = mock(ConnectedPlayer.class);
  private final MinecraftConnection client = mock(MinecraftConnection.class);
  private final List<Object> sentToClient = new ArrayList<>();
  private final List<PlayerConfigurationResourcePackEvent> events = new ArrayList<>();
  private final List<Object> sentToLobby = new ArrayList<>();
  private final List<Object> sentToSurvival = new ArrayList<>();
  private final VelocityServerConnection lobby = connection(this.sentToLobby);
  private final VelocityServerConnection survival = connection(this.sentToSurvival);
  private final KnownPacksPacket knownPacks = new KnownPacksPacket();
  private ResourcePackInfo[] chosen = {FIRST};
  private ClientConfigSessionHandler handler;
  private ResourcePackHandler packs;

  private static ResourcePackInfo pack(int number) {
    return ResourcePackInfo.resourcePackInfo(new UUID(0, number),
        URI.create("https://example.com/" + number), ("" + number).repeat(40));
  }

  private VelocityServerConnection connection(List<Object> sent) {
    VelocityServerConnection connection = mock(VelocityServerConnection.class);
    MinecraftConnection backend = mock(MinecraftConnection.class);
    when(connection.getPlayer()).thenReturn(this.player);
    when(connection.ensureConnected()).thenReturn(backend);
    when(connection.getConnection()).thenReturn(backend);
    when(connection.getPreviousServer()).thenReturn(Optional.empty());
    when(backend.write(any())).thenAnswer(call -> {
      sent.add(call.getArgument(0));
      return null;
    });
    return connection;
  }

  @BeforeEach
  void setUp() {
    this.channel.freezeTime();
    setUp(ProtocolVersion.MINECRAFT_1_21);
  }

  private void setUp(ProtocolVersion version) {
    VelocityEventManager eventManager = mock(VelocityEventManager.class);
    when(eventManager.fire(any())).thenAnswer(call -> {
      if (call.getArgument(0) instanceof PlayerConfigurationResourcePackEvent event) {
        this.events.add(event);
        event.setResourcePacks(this.chosen.length == 0 ? null
            : ResourcePackRequest.resourcePackRequest().packs(Arrays.asList(this.chosen)).build());
      }
      return CompletableFuture.completedFuture(call.getArgument(0));
    });
    when(this.server.getEventManager()).thenReturn(eventManager);
    when(this.server.getPearlWireConfiguration().resourcePacks())
        .thenReturn(new PearlWireConfiguration.ResourcePacks(true, true));
    when(this.server.getObfuscatedPackRegistry()).thenReturn(new ObfuscatedPackRegistry());

    when(this.client.eventLoop()).thenReturn(this.channel.eventLoop());
    when(this.client.getChannel()).thenReturn(this.channel);
    when(this.client.getState()).thenReturn(StateRegistry.CONFIG);
    when(this.client.write(any())).thenAnswer(call -> {
      this.sentToClient.add(call.getArgument(0));
      return null;
    });
    when(this.player.getProtocolVersion()).thenReturn(version);
    when(this.player.getConnection()).thenReturn(this.client);
    this.packs = ResourcePackHandler.create(this.player, this.server);
    when(this.player.resourcePackHandler()).thenReturn(this.packs);
    this.handler = new ClientConfigSessionHandler(this.server, this.player);
    this.handler.activated();
  }

  @AfterEach
  void tearDown() {
    this.channel.finishAndReleaseAll();
  }

  private void setServers(@Nullable VelocityServerConnection inFlight,
      @Nullable VelocityServerConnection connected) {
    when(this.player.getConnectionInFlight()).thenReturn(inFlight);
    when(this.player.getConnectedServer()).thenReturn(connected);
    when(this.player.getConnectionInFlightOrConnectedServer())
        .thenReturn(inFlight != null ? inFlight : connected);
  }

  private void answerKnownPacks() {
    this.handler.handle(this.knownPacks);
    this.channel.runPendingTasks();
  }

  private void respond(ResourcePackInfo pack, Status status) {
    this.handler.handle(new ResourcePackResponsePacket(pack.id(), pack.hash(), status));
    this.channel.runPendingTasks();
  }

  private void advance(int seconds) {
    for (int i = 0; i < seconds; i++) {
      this.channel.advanceTimeBy(1, TimeUnit.SECONDS);
      this.channel.runScheduledPendingTasks();
      this.channel.runPendingTasks();
    }
  }

  private List<UUID> requestedPacks() {
    return this.sentToClient.stream()
        .filter(ResourcePackRequestPacket.class::isInstance)
        .map(packet -> ((ResourcePackRequestPacket) packet).getId())
        .toList();
  }

  /** Lets the player finish the configuration, and prepares for the next one. */
  private void joinLobby() {
    setServers(this.lobby, null);
    answerKnownPacks();
    respond(FIRST, Status.SUCCESSFUL);
    this.handler.deactivated();
    this.handler.activated();
    this.sentToLobby.clear();
    this.sentToClient.clear();
    this.events.clear();
  }

  @Test
  void waitsForPackBeforeServerContinues() {
    setServers(this.lobby, null);
    answerKnownPacks();
    respond(FIRST, Status.ACCEPTED);
    respond(FIRST, Status.DOWNLOADED);
    advance(ConfigurationResourcePacks.MAX_SECONDS - 1);
    assertEquals(List.of(FIRST.id()), requestedPacks());
    assertEquals(List.of(), this.sentToLobby);
    verify(this.player, atLeast(10)).sendKeepAlive();

    respond(FIRST, Status.SUCCESSFUL);
    // The server doesn't know the pack, so it gets no response to it
    assertEquals(List.of(this.knownPacks), this.sentToLobby);
    assertTrue(this.events.getFirst().isFirstJoin());

    this.handler.handleBackendFinishUpdate(this.lobby);
    this.channel.runPendingTasks();
    assertTrue(this.sentToClient.contains(FinishedUpdatePacket.INSTANCE));
    assertEquals(1, this.events.size());
  }

  @Test
  void waitsForAllPacks() {
    this.chosen = new ResourcePackInfo[] {FIRST, SECOND};
    setServers(this.lobby, null);
    answerKnownPacks();
    assertEquals(List.of(FIRST.id(), SECOND.id()), requestedPacks());

    respond(SECOND, Status.SUCCESSFUL);
    assertEquals(List.of(), this.sentToLobby);
    respond(FIRST, Status.SUCCESSFUL);
    assertEquals(List.of(this.knownPacks), this.sentToLobby);
  }

  @Test
  void continuesWithoutPacks() {
    this.chosen = new ResourcePackInfo[0];
    setServers(this.lobby, null);
    answerKnownPacks();
    assertEquals(List.of(this.knownPacks), this.sentToLobby);
    assertEquals(List.of(), this.sentToClient);
  }

  @ParameterizedTest
  @EnumSource(value = Status.class,
      names = {"DECLINED", "FAILED_DOWNLOAD", "INVALID_URL", "FAILED_RELOAD", "DISCARDED"})
  void continuesIfPackFails(Status status) {
    setServers(this.lobby, null);
    answerKnownPacks();
    respond(FIRST, status);
    assertEquals(List.of(this.knownPacks), this.sentToLobby);
  }

  @Test
  void continuesIfClientDoesNotRespond() {
    setServers(this.lobby, null);
    answerKnownPacks();
    advance(ConfigurationResourcePacks.MAX_SECONDS);
    assertEquals(List.of(this.knownPacks), this.sentToLobby);
  }

  @Test
  void continuesIfPackIsRemoved() {
    setServers(this.lobby, null);
    answerKnownPacks();
    this.packs.clearAppliedResourcePacks();
    advance(1);
    assertEquals(List.of(this.knownPacks), this.sentToLobby);
  }

  @Test
  void stopsIfPlayerLeaves() {
    setServers(this.lobby, null);
    answerKnownPacks();
    when(this.client.isClosed()).thenReturn(true);
    advance(ConfigurationResourcePacks.MAX_SECONDS);
    assertEquals(List.of(), this.sentToLobby);
  }

  @Test
  void keepsPackOnServerSwitch() {
    joinLobby();
    when(this.survival.getPreviousServer()).thenReturn(Optional.of(mock(RegisteredServer.class)));
    setServers(this.survival, null);
    answerKnownPacks();

    assertEquals(List.of(this.knownPacks), this.sentToSurvival);
    assertEquals(List.of(), this.sentToClient);
    assertFalse(this.events.getFirst().isFirstJoin());
  }

  @Test
  void addsPackOnServerSwitch() {
    joinLobby();
    this.chosen = new ResourcePackInfo[] {FIRST, SECOND};
    setServers(this.survival, null);
    answerKnownPacks();
    assertEquals(List.of(SECOND.id()), requestedPacks());
    assertEquals(List.of(), this.sentToSurvival);

    respond(SECOND, Status.SUCCESSFUL);
    assertEquals(List.of(this.knownPacks), this.sentToSurvival);
    assertEquals(2, this.packs.getAppliedResourcePacks().size());
    assertFalse(this.sentToClient.stream().anyMatch(RemoveResourcePackPacket.class::isInstance));
  }

  @Test
  void sendsPackAgainThatServerHasRemoved() {
    joinLobby();
    this.packs.clearAppliedResourcePacks();
    this.packs.getDeduplicator().removeForServer(null);
    setServers(this.survival, null);
    answerKnownPacks();
    assertEquals(1, requestedPacks().size());

    // The client still has the old pack, which goes away with the new one
    respond(FIRST, Status.SUCCESSFUL);
    assertEquals(List.of(this.knownPacks), this.sentToSurvival);
    assertTrue(this.packs.hasPackAppliedByHash(
        this.packs.getFirstAppliedPack().getHash()));
  }

  @Test
  void isNotFirstJoinIfServerConfiguresAgain() {
    joinLobby();
    setServers(null, this.lobby);
    answerKnownPacks();
    assertEquals(List.of(this.knownPacks), this.sentToLobby);
    assertFalse(this.events.getFirst().isFirstJoin());
  }

  @Test
  void continuesWithOtherServerIfFirstOneIsLost() {
    setServers(this.lobby, null);
    answerKnownPacks();

    setServers(this.survival, null);
    KnownPacksPacket response = new KnownPacksPacket();
    this.handler.handle(response);
    this.channel.runPendingTasks();
    assertEquals(2, this.events.size());
    // The client already loads the pack
    assertEquals(List.of(FIRST.id()), requestedPacks());

    respond(FIRST, Status.SUCCESSFUL);
    advance(ConfigurationResourcePacks.MAX_SECONDS);
    assertEquals(1, this.sentToSurvival.size());
    assertTrue(this.sentToSurvival.getFirst() == response);
    assertEquals(List.of(), this.sentToLobby);
  }

  @Test
  void doesNotContinueForLostServer() {
    setServers(this.lobby, null);
    answerKnownPacks();
    setServers(this.survival, null);
    respond(FIRST, Status.SUCCESSFUL);
    assertEquals(List.of(), this.sentToLobby);
    assertEquals(List.of(), this.sentToSurvival);
  }

  @ParameterizedTest
  @EnumSource(value = ProtocolVersion.class, names = {"MINECRAFT_1_20_3", "MINECRAFT_1_21"})
  void waitsAfterServerHasFinished(ProtocolVersion version) {
    setUp(version);
    this.sentToClient.clear();
    setServers(this.lobby, null);
    this.handler.handleBackendFinishUpdate(this.lobby);
    this.channel.runPendingTasks();
    int limit = version == ProtocolVersion.MINECRAFT_1_21
        ? ConfigurationResourcePacks.MAX_SECONDS_AFTER_FINISH : ConfigurationResourcePacks.MAX_SECONDS;
    advance(limit - 1);
    assertEquals(1, this.sentToClient.size());

    advance(1);
    assertEquals(FinishedUpdatePacket.INSTANCE, this.sentToClient.getLast());
  }
}
