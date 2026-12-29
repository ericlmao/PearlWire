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

package org.pearlwire.proxy.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.network.ProtocolState;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.command.VelocityCommandManager;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.util.ConnectionRequestResults;
import com.velocitypowered.proxy.event.MockEventManager;
import com.velocitypowered.proxy.testutil.FakePluginManager;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pearlwire.proxy.config.PearlWireConfiguration;
import org.pearlwire.proxy.queue.store.LocalQueueStore;
import org.pearlwire.proxy.queue.store.QueueMember;
import org.pearlwire.proxy.queue.store.QueueSnapshot;
import org.pearlwire.proxy.queue.store.QueueStore;
import org.pearlwire.proxy.queue.store.QueueStoreException;

class QueueManagerTest {

  private static final String SETTINGS = """
      [queue]
      send-interval = 1
      max-attempts = 2
      retry-delay = 5
      requeue-on-kick = true
      [queue.commands]
      kpvp = "KitPvP"
      server = "lobby"
      [queue.groups]
      lobby = ["lobby-1", "lobby-2"]
      [queue.waiting-servers]
      limbo = "lobby"
      """;

  @TempDir
  private Path directory;
  private final VelocityServer server = mock(VelocityServer.class);
  private final Map<String, RegisteredServer> servers = new HashMap<>();
  private final Map<String, CompletableFuture<ServerPing>> pings = new HashMap<>();
  private final VelocityCommandManager commands =
      new VelocityCommandManager(new MockEventManager(), new FakePluginManager());
  private long now = 100_000;
  private boolean broken;
  private String brokenOperation = "";
  private boolean lost;
  private UUID unrestorable;
  private QueueManager manager;

  @BeforeEach
  void setUp() throws IOException {
    when(this.server.getCommandManager()).thenReturn(this.commands);
    when(this.server.getServer(any())).thenAnswer(call -> Optional.ofNullable(
        this.servers.get(call.<String>getArgument(0).toLowerCase(Locale.ROOT))));
    when(this.server.getAllServers()).thenAnswer(call -> List.copyOf(this.servers.values()));
    VelocityConfiguration velocity = mock(VelocityConfiguration.class);
    when(velocity.getConnectTimeout()).thenReturn(5000);
    when(velocity.getReadTimeout()).thenReturn(30000);
    when(this.server.getConfiguration()).thenReturn(velocity);
    for (String name : List.of("limbo", "KitPvP", "lobby-1", "lobby-2")) {
      addServer(name);
      setPlayers(name, 0, 100);
    }

    ScheduledExecutorService worker = mock(ScheduledExecutorService.class);
    doAnswer(call -> {
      call.<Runnable>getArgument(0).run();
      return null;
    }).when(worker).execute(any());
    this.manager = new QueueManager(this.server, worker, () -> this.now, settings -> store());
    load(SETTINGS);
  }

  private void load(String settings) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, settings);
    PearlWireConfiguration configuration = PearlWireConfiguration.read(path);
    when(this.server.getPearlWireConfiguration()).thenReturn(configuration);
    this.manager.reload();
  }

  /**
   * Creates a store that fails while {@link #broken} is set, and loses all data when {@link #lost}
   * is set.
   */
  private QueueStore store() {
    AtomicReference<QueueStore> store =
        new AtomicReference<>(new LocalQueueStore(() -> this.now));
    return mock(QueueStore.class, call -> {
      String operation = call.getMethod().getName();
      if (this.broken || operation.equals(this.brokenOperation)
          || (operation.equals("join")
          && call.<QueueMember>getArgument(0).id().equals(this.unrestorable))) {
        throw new QueueStoreException("broken", null);
      }
      if (this.lost && operation.equals("sync")) {
        this.lost = false;
        store.set(new LocalQueueStore(() -> this.now));
        return new QueueSnapshot(true, Set.of(), List.of());
      }
      return call.getMethod().invoke(store.get(), call.getArguments());
    });
  }

  private void addServer(String name) {
    RegisteredServer registered = mock(RegisteredServer.class);
    when(registered.getServerInfo())
        .thenReturn(new ServerInfo(name, InetSocketAddress.createUnresolved("localhost", 1)));
    when(registered.ping(any())).thenAnswer(call -> this.pings.get(name).copy());
    this.servers.put(name.toLowerCase(Locale.ROOT), registered);
  }

  private void setPlayers(String name, int online, int max) {
    ServerPing ping = mock(ServerPing.class);
    when(ping.getPlayers())
        .thenReturn(Optional.of(new ServerPing.Players(online, max, List.of())));
    this.pings.put(name, CompletableFuture.completedFuture(ping));
  }

  private void setOffline(String name) {
    this.pings.put(name, CompletableFuture.failedFuture(new IOException("offline")));
  }

  private void advance(Duration duration) {
    for (long passed = 0; passed < duration.toMillis(); passed += 250) {
      this.now += 250;
      this.manager.tick();
    }
  }

  /** A player who records what happens to them. */
  private final class TestPlayer {

    private final Player player = mock(Player.class);
    private final List<String> messages = new ArrayList<>();
    private final List<String> requests = new ArrayList<>();
    private CompletableFuture<ConnectionRequestBuilder.Result> connection =
        new CompletableFuture<>();

    private TestPlayer(String name, UUID id) {
      when(this.player.getUniqueId()).thenReturn(id);
      when(this.player.getUsername()).thenReturn(name);
      when(this.player.isActive()).thenReturn(true);
      when(this.player.getProtocolState()).thenReturn(ProtocolState.PLAY);
      when(this.player.getPermissionValue(any())).thenReturn(Tristate.UNDEFINED);
      when(this.player.getCurrentServer()).thenReturn(Optional.empty());
      doAnswer(call -> this.messages.add(
          PlainTextComponentSerializer.plainText().serialize(call.getArgument(0))))
          .when(this.player).sendMessage(any(Component.class));
      when(this.player.createConnectionRequest(any())).thenAnswer(call -> {
        RegisteredServer target = call.getArgument(0);
        this.requests.add(target.getServerInfo().getName());
        this.connection = new CompletableFuture<>();
        ConnectionRequestBuilder request = mock(ConnectionRequestBuilder.class);
        when(request.connect()).thenReturn(this.connection);
        return request;
      });
    }

    private void moveTo(String name) {
      ServerConnection current = mock(ServerConnection.class);
      ServerInfo info = server(name).getServerInfo();
      when(current.getServerInfo()).thenReturn(info);
      when(this.player.getCurrentServer()).thenReturn(Optional.of(current));
      manager.onServerJoin(this.player);
    }

    private void accept() {
      String target = this.requests.getLast();
      moveTo(target);
      this.connection.complete(ConnectionRequestResults.successful(server(target)));
    }

    private void refuse(String reason) {
      this.connection.complete(ConnectionRequestResults.forDisconnect(Component.text(reason),
          server(this.requests.getLast())));
    }

    private void disconnect() {
      when(this.player.isActive()).thenReturn(false);
      manager.onDisconnect(this.player);
    }

    private boolean isQueued() {
      return manager.sendPosition(this.player).join();
    }

    private String lastMessage() {
      return this.messages.getLast();
    }
  }

  private RegisteredServer server(String name) {
    return this.servers.get(name.toLowerCase(Locale.ROOT));
  }

  private TestPlayer connect(String name) {
    TestPlayer player = new TestPlayer(name, UUID.randomUUID());
    player.moveTo("lobby-1");
    return player;
  }

  @Test
  void sendsPlayersOneAfterAnother() {
    TestPlayer alice = connect("Alice");
    TestPlayer bob = connect("Bob");
    this.manager.join(alice.player, "kitpvp");
    this.manager.join(bob.player, "KITPVP");

    assertEquals(List.of("KitPvP"), alice.requests);
    assertEquals("Sending you to KitPvP...", alice.lastMessage());
    assertEquals(List.of(), bob.requests);
    assertEquals("You joined the queue for KitPvP. You are #1 of 1. Leave", bob.lastMessage());

    alice.accept();
    assertFalse(alice.isQueued());
    advance(Duration.ofSeconds(1));
    assertEquals(List.of("KitPvP"), bob.requests);
  }

  @Test
  void waitsUntilServerHasSpace() {
    TestPlayer alice = connect("Alice");
    setOffline("KitPvP");
    this.manager.join(alice.player, "kitpvp");
    advance(Duration.ofSeconds(11));

    assertEquals(List.of(), alice.requests);
    assertTrue(alice.lastMessage().endsWith("The server is offline"), alice.lastMessage());
    verify(alice.player, never()).disconnect(any());

    setPlayers("KitPvP", 100, 100);
    advance(Duration.ofSeconds(11));
    assertEquals(List.of(), alice.requests);
    assertTrue(alice.lastMessage().endsWith("The server is full"), alice.lastMessage());

    setPlayers("KitPvP", 99, 100);
    advance(Duration.ofSeconds(3));
    assertEquals(List.of("KitPvP"), alice.requests);
  }

  @Test
  void retriesAndGivesUp() {
    TestPlayer alice = connect("Alice");
    this.manager.join(alice.player, "kitpvp");
    alice.refuse("Try later");
    assertEquals("Unable to connect to KitPvP: Try later", alice.lastMessage());
    advance(Duration.ofSeconds(4));
    assertEquals(1, alice.requests.size());

    advance(Duration.ofSeconds(1));
    assertEquals(2, alice.requests.size());
    alice.refuse("Try later");
    assertFalse(alice.isQueued());
    assertTrue(alice.lastMessage().contains("could not be joined"));
  }

  @Test
  void removesBannedPlayer() {
    TestPlayer alice = connect("Alice");
    this.manager.join(alice.player, "kitpvp");
    alice.refuse("You are BANNED from this server");

    assertFalse(alice.isQueued());
    assertTrue(alice.lastMessage().endsWith("You are BANNED from this server"));
  }

  @Test
  void leavesQueueWhileConnecting() {
    setOffline("limbo");
    TestPlayer alice = connect("Alice");
    this.manager.join(alice.player, "kitpvp");
    this.manager.leave(alice.player);
    this.manager.join(alice.player, "limbo");
    alice.refuse("Try later");

    assertEquals("You joined the queue for limbo. You are #1 of 1. Leave", alice.lastMessage());
    this.manager.leave(alice.player);
    assertEquals("You left the queue for limbo.", alice.lastMessage());
    this.manager.leave(alice.player);
    assertEquals("You are not in a queue.", alice.lastMessage());
  }

  @Test
  void checksIfPlayerMayJoin() throws IOException {
    TestPlayer alice = connect("Alice");
    this.manager.join(alice.player, "<red>nothing");
    assertEquals("There is no queue called <red>nothing.", alice.lastMessage());
    this.manager.join(alice.player, "lobby");
    assertEquals("You are already connected to lobby.", alice.lastMessage());

    when(alice.player.getPermissionValue("pearlwire.queue.join.kitpvp"))
        .thenReturn(Tristate.FALSE);
    this.manager.join(alice.player, "kitpvp");
    assertEquals("You are not allowed to join the queue for KitPvP.", alice.lastMessage());

    load("queue.require-permission = true");
    this.manager.join(alice.player, "limbo");
    assertEquals("You are not allowed to join the queue for limbo.", alice.lastMessage());
    when(alice.player.getPermissionValue("pearlwire.queue.join.limbo")).thenReturn(Tristate.TRUE);
    this.manager.join(alice.player, "limbo");
    assertTrue(alice.isQueued());
  }

  @Test
  void prefersHigherPriority() {
    this.manager.setPaused("kitpvp", true);
    advance(Duration.ofSeconds(1));
    TestPlayer alice = connect("Alice");
    TestPlayer bob = connect("Bob");
    when(bob.player.hasPermission("pearlwire.queue.priority.kitpvp.7")).thenReturn(true);
    this.manager.join(alice.player, "kitpvp");
    this.manager.join(bob.player, "kitpvp");

    assertEquals("You joined the queue for KitPvP. You are #1 of 2. Leave", bob.lastMessage());
    this.manager.setPaused("kitpvp", false);
    advance(Duration.ofSeconds(1));
    assertEquals(List.of("KitPvP"), bob.requests);
    assertEquals(List.of(), alice.requests);
  }

  @Test
  void keepsPlaceAfterReconnect() {
    setOffline("KitPvP");
    TestPlayer alice = connect("Alice");
    TestPlayer bob = connect("Bob");
    this.manager.join(alice.player, "kitpvp");
    this.manager.join(bob.player, "kitpvp");
    alice.disconnect();
    advance(Duration.ofSeconds(30));

    TestPlayer returned = new TestPlayer("Alice", alice.player.getUniqueId());
    returned.moveTo("lobby-1");
    assertEquals("You are back in the queue for KitPvP. You are #1 of 2.", returned.lastMessage());
  }

  @Test
  void keepsPlaceIfNewConnectionReplacesOldOne() {
    setOffline("KitPvP");
    TestPlayer alice = connect("Alice");
    this.manager.join(alice.player, "kitpvp");
    TestPlayer returned = new TestPlayer("Alice", alice.player.getUniqueId());
    returned.moveTo("lobby-1");
    alice.disconnect();
    advance(Duration.ofSeconds(2));

    assertTrue(returned.isQueued());
    assertTrue(returned.messages.stream().noneMatch(message -> message.contains("removed")));
  }

  @Test
  void queuesPlayersOnWaitingServer() {
    TestPlayer alice = new TestPlayer("Alice", UUID.randomUUID());
    setPlayers("lobby-1", 5, 100);
    alice.moveTo("limbo");

    assertEquals(List.of("lobby-2"), alice.requests);
    alice.accept();
    assertFalse(alice.isQueued());
  }

  @Test
  void requeuesKickedPlayer() {
    TestPlayer alice = connect("Alice");
    alice.moveTo("KitPvP");
    setOffline("KitPvP");
    this.manager.onKick(alice.player, server("kitpvp"),
        Component.translatable("velocity.error.internal-server-connection-error"));
    alice.moveTo("limbo");
    assertEquals("You joined the queue for KitPvP. You are #1 of 1. Leave", alice.lastMessage());

    TestPlayer bob = connect("Bob");
    bob.moveTo("KitPvP");
    this.manager.onKick(bob.player, server("kitpvp"), Component.text("Flying is not allowed"));
    bob.moveTo("lobby-1");
    assertFalse(bob.isQueued());
  }

  @Test
  void removesPlayerWhoReachesServerOtherwise() {
    setOffline("KitPvP");
    TestPlayer alice = connect("Alice");
    this.manager.join(alice.player, "kitpvp");
    alice.moveTo("limbo");
    assertTrue(alice.isQueued());
    alice.moveTo("KitPvP");
    assertFalse(alice.isQueued());
  }

  @Test
  void recoversFromUnavailableStore() {
    setOffline("KitPvP");
    TestPlayer alice = connect("Alice");
    TestPlayer bob = connect("Bob");
    this.manager.join(alice.player, "kitpvp");
    this.manager.join(bob.player, "kitpvp");

    TestPlayer carol = connect("Carol");
    this.broken = true;
    advance(Duration.ofSeconds(2));
    this.manager.join(carol.player, "kitpvp");
    assertEquals("The queue is not available right now. Try again later.", carol.lastMessage());
    alice.disconnect();
    TestPlayer dave = new TestPlayer("Dave", UUID.randomUUID());
    dave.moveTo("limbo");

    this.broken = false;
    setPlayers("KitPvP", 0, 100);
    advance(Duration.ofSeconds(8));
    assertEquals(List.of(), alice.requests);
    assertEquals(List.of("KitPvP"), bob.requests);
    assertEquals(1, dave.requests.size());
  }

  @Test
  void restoresLostPlayersEvenIfItFailsAtFirst() {
    this.manager.setPaused("kitpvp", true);
    advance(Duration.ofSeconds(1));
    TestPlayer alice = connect("Alice");
    TestPlayer bob = connect("Bob");
    this.manager.join(alice.player, "kitpvp");
    this.manager.join(bob.player, "kitpvp");

    this.lost = true;
    this.brokenOperation = "join";
    advance(Duration.ofSeconds(2));
    this.brokenOperation = "";
    advance(Duration.ofSeconds(10));

    assertTrue(alice.isQueued());
    assertTrue(alice.lastMessage().contains("#1 of 2"), alice.lastMessage());
    assertTrue(bob.isQueued());
    assertTrue(bob.lastMessage().endsWith("Paused"), bob.lastMessage());
    assertEquals(List.of(), bob.requests);
  }

  @Test
  void keepsPlaceOfPlayerWhoDisconnectsBeforeRestoreIsRepeated() {
    this.manager.setPaused("kitpvp", true);
    advance(Duration.ofSeconds(1));
    TestPlayer alice = connect("Alice");
    TestPlayer bob = connect("Bob");
    this.manager.join(alice.player, "kitpvp");
    this.manager.join(bob.player, "kitpvp");

    this.lost = true;
    this.unrestorable = bob.player.getUniqueId();
    advance(Duration.ofSeconds(2));
    alice.disconnect();
    this.unrestorable = null;
    advance(Duration.ofSeconds(10));
    TestPlayer returned = new TestPlayer("Alice", alice.player.getUniqueId());
    returned.moveTo("lobby-1");

    assertEquals("You are back in the queue for KitPvP. You are #1 of 2.", returned.lastMessage());
  }

  @Test
  void settlesConnectionThatCompletedWhileStoreWasUnavailable() {
    TestPlayer alice = connect("Alice");
    this.manager.join(alice.player, "kitpvp");
    this.broken = true;
    alice.accept();
    this.broken = false;
    advance(Duration.ofSeconds(6));

    assertFalse(alice.isQueued());
    assertEquals(1, alice.requests.size());
  }

  @Test
  void movesPlayersWhenStoreChanges() throws IOException {
    setOffline("KitPvP");
    TestPlayer alice = connect("Alice");
    TestPlayer bob = connect("Bob");
    this.manager.join(alice.player, "kitpvp");
    this.manager.join(bob.player, "kitpvp");

    load(SETTINGS + "[queue.redis]\nenabled = true\n");
    assertTrue(alice.isQueued());
    assertTrue(bob.lastMessage().contains("#2 of 2") || bob.isQueued());

    load("queue.enabled = false");
    assertEquals("You were removed from the queue for KitPvP.", alice.lastMessage());
    assertFalse(this.commands.hasCommand("queue"));
  }

  @Test
  void removesPlayersOfRemovedGroup() throws IOException {
    setOffline("lobby-1");
    setOffline("lobby-2");
    TestPlayer alice = new TestPlayer("Alice", UUID.randomUUID());
    alice.moveTo("limbo");
    assertTrue(alice.isQueued());

    load("[queue.groups]\nhub = [\"lobby-1\"]");
    assertFalse(alice.isQueued());
    assertEquals("You were removed from the queue for lobby.", alice.lastMessage());
  }

  @Test
  void sendsOthersWhilePlayerSwitchesServers() {
    this.manager.setPaused("kitpvp", true);
    advance(Duration.ofSeconds(1));
    TestPlayer alice = connect("Alice");
    TestPlayer bob = connect("Bob");
    this.manager.join(alice.player, "kitpvp");
    this.manager.join(bob.player, "kitpvp");
    when(alice.player.getCurrentServer()).thenReturn(Optional.empty());
    this.manager.setPaused("kitpvp", false);
    advance(Duration.ofSeconds(1));

    assertEquals(List.of("KitPvP"), bob.requests);
    advance(Duration.ofSeconds(10));
    assertEquals(List.of(), alice.requests);
    alice.moveTo("limbo");
    advance(Duration.ofSeconds(3));
    assertEquals(List.of("KitPvP"), alice.requests);
  }

  @Test
  void waitsForSlowConnection() {
    TestPlayer alice = connect("Alice");
    this.manager.join(alice.player, "kitpvp");
    when(alice.player.getCurrentServer()).thenReturn(Optional.empty());
    advance(Duration.ofMinutes(2));
    assertEquals(1, alice.requests.size());

    alice.accept();
    assertFalse(alice.isQueued());
  }

  @Test
  void noticesArrivalWhileStoreWasUnavailable() {
    setOffline("lobby-2");
    setPlayers("lobby-1", 100, 100);
    TestPlayer alice = new TestPlayer("Alice", UUID.randomUUID());
    alice.moveTo("limbo");
    assertTrue(alice.isQueued());
    this.broken = true;
    advance(Duration.ofSeconds(1));
    alice.moveTo("lobby-1");
    this.broken = false;
    setPlayers("lobby-2", 0, 100);
    advance(Duration.ofSeconds(8));

    assertFalse(alice.isQueued());
    assertEquals(List.of(), alice.requests);
  }

  @Test
  void tellsKickedPlayer() {
    setOffline("KitPvP");
    TestPlayer alice = connect("Alice");
    this.manager.join(alice.player, "kitpvp");

    assertEquals(Optional.of("kitpvp"), this.manager.kick("alice").join());
    advance(Duration.ofSeconds(1));
    assertEquals("You were removed from the queue for KitPvP.", alice.lastMessage());
  }

  @Test
  void registersCommands() throws IOException {
    TestPlayer alice = connect("Alice");
    assertTrue(this.commands.executeAsync(alice.player, "kpvp").join());
    assertEquals(List.of("KitPvP"), alice.requests);
    assertTrue(this.commands.executeAsync(alice.player, "leavequeue").join());
    assertEquals("You left the queue for KitPvP.", alice.lastMessage());

    assertEquals(List.of("KitPvP"),
        this.commands.offerSuggestions(alice.player, "queue kit").join());
    assertFalse(this.commands.executeAsync(alice.player, "queueadmin list").join());

    when(alice.player.getPermissionValue("pearlwire.command.queue")).thenReturn(Tristate.FALSE);
    assertFalse(this.commands.executeAsync(alice.player, "kpvp").join());
    assertFalse(this.commands.executeAsync(alice.player, "queue kitpvp").join());

    load("[queue.commands]\npvp = \"kitpvp\"");
    assertFalse(this.commands.hasCommand("kpvp"));
    assertTrue(this.commands.hasCommand("pvp"));
  }

  @Test
  void formatsDuration() {
    assertEquals("0s", QueueManager.formatDuration(Duration.ZERO));
    assertEquals("2s", QueueManager.formatDuration(Duration.ofMillis(1500)));
    assertEquals("2m 5s", QueueManager.formatDuration(Duration.ofSeconds(125)));
    assertEquals("1h 1m", QueueManager.formatDuration(Duration.ofSeconds(3660)));
  }
}
