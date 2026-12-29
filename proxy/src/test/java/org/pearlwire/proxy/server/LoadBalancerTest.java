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

package org.pearlwire.proxy.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent.DisconnectPlayer;
import com.velocitypowered.api.event.player.KickedFromServerEvent.RedirectPlayer;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pearlwire.proxy.config.PearlWireConfiguration;

class LoadBalancerTest {

  private static final KickedFromServerEvent.ServerKickResult DISCONNECT =
      DisconnectPlayer.create(Component.empty());

  @TempDir
  private Path directory;
  private final VelocityServer server = mock(VelocityServer.class);
  private final Map<String, RegisteredServer> servers = new HashMap<>();
  private final Map<String, CompletableFuture<ServerPing>> pings = new HashMap<>();
  private long now = 100_000;
  private LoadBalancer balancer;

  @BeforeEach
  void setUp() {
    when(this.server.getServer(any())).thenAnswer(call -> Optional.ofNullable(
        this.servers.get(call.<String>getArgument(0).toLowerCase(Locale.ROOT))));
    VelocityConfiguration velocity = mock(VelocityConfiguration.class);
    when(velocity.getForcedHosts()).thenReturn(Map.of("games.example.com", List.of("hub")));
    when(this.server.getConfiguration()).thenReturn(velocity);
    for (String name : List.of("hub", "A", "b", "c")) {
      RegisteredServer registered = mock(RegisteredServer.class);
      when(registered.getServerInfo())
          .thenReturn(new ServerInfo(name, InetSocketAddress.createUnresolved("localhost", 1)));
      when(registered.ping(any())).thenAnswer(call -> this.pings.get(name).copy());
      this.servers.put(name.toLowerCase(Locale.ROOT), registered);
      setPlayers(name, 0, 100);
    }
    this.balancer = new LoadBalancer(this.server, () -> this.now);
  }

  private void load(String strategy) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, """
        [load-balancing]
        servers = ["a", "B", "c", "unknown"]
        strategy = "%s"
        """.formatted(strategy));
    PearlWireConfiguration configuration = PearlWireConfiguration.read(path);
    when(this.server.getPearlWireConfiguration()).thenReturn(configuration);
    this.balancer.reload();
  }

  private void setPlayers(String name, int online, int max) {
    setPing(name, Optional.of(new ServerPing.Players(online, max, List.of())));
  }

  private void setPing(String name, Optional<ServerPing.Players> players) {
    ServerPing ping = mock(ServerPing.class);
    when(ping.getPlayers()).thenReturn(players);
    this.pings.put(name, CompletableFuture.completedFuture(ping));
  }

  private void setOffline(String name) {
    this.pings.put(name, CompletableFuture.failedFuture(new IOException("offline")));
  }

  private void advance(long millis) {
    this.now += millis;
    this.balancer.refresh();
  }

  private static Player player() {
    Player player = mock(Player.class);
    when(player.isActive()).thenReturn(true);
    when(player.getVirtualHost()).thenReturn(Optional.empty());
    return player;
  }

  /** Lets a player join and returns the name of their server. */
  private String join(Player player) {
    PlayerChooseInitialServerEvent event =
        new PlayerChooseInitialServerEvent(player, this.servers.get("hub"));
    this.balancer.onChooseInitialServer(event);
    return event.getInitialServer().orElseThrow().getServerInfo().getName();
  }

  private Set<String> joinMany() {
    Set<String> chosen = new HashSet<>();
    for (int i = 0; i < 200; i++) {
      chosen.add(join(player()));
    }
    return chosen;
  }

  private void arrive(Player player) {
    this.balancer.onServerJoin(new ServerPostConnectEvent(player, null));
  }

  /** Kicks a player and returns the name of their next server, or {@code null} for none. */
  private String kick(Player player, String name) {
    KickedFromServerEvent event = new KickedFromServerEvent(player,
        this.servers.get(name.toLowerCase(Locale.ROOT)), null,
        Component.empty(), false, DISCONNECT);
    this.balancer.onKick(event);
    if (event.getResult() instanceof RedirectPlayer redirect) {
      return redirect.getServer().getServerInfo().getName();
    }
    assertSame(DISCONNECT, event.getResult());
    return null;
  }

  @Test
  void randomUsesAllOnlineServers() throws IOException {
    setPlayers("A", 100, 100);
    setOffline("c");
    load("RANDOM");

    assertEquals(Set.of("A", "b"), joinMany());
  }

  @Test
  void leastFullComparesShareOfSlots() throws IOException {
    setPlayers("A", 15, 20);
    setPlayers("b", 50, 200);
    setPlayers("c", 30, 100);
    load("LEAST_FULL");

    assertEquals("b", join(player()));
  }

  @Test
  void leastFullComparesPlayersIfLimitIsHidden() throws IOException {
    setPlayers("A", 15, 20);
    setPlayers("b", 50, 200);
    setPing("c", Optional.empty());
    List<Player> players = Collections.nCopies(20, player());
    when(this.servers.get("c").getPlayersConnected()).thenReturn(players);
    load("LEAST_FULL");

    assertEquals("A", join(player()));
  }

  @Test
  void leastFullSpreadsPlayersWhoJoinAtOnce() throws IOException {
    load("LEAST_FULL");

    Map<String, Integer> counts = new HashMap<>();
    for (int i = 0; i < 30; i++) {
      Player player = player();
      counts.merge(join(player), 1, Integer::sum);
      if (i % 2 == 0) {
        arrive(player);
      }
    }

    assertEquals(Map.of("A", 10, "b", 10, "c", 10), counts);
  }

  @Test
  void countsPlayersOnlyUntilServerDoes() throws IOException {
    setPlayers("b", 2, 100);
    setPlayers("c", 100, 100);
    load("LEAST_FULL");
    Player first = player();
    assertEquals("A", join(first));
    arrive(first);

    setPlayers("A", 1, 100);
    advance(2000);

    // With the first player counted twice, this would be a tie
    assertEquals("A", join(player()));
  }

  @Test
  void ignoresPlayersWhoLeft() throws IOException {
    setPlayers("b", 1, 100);
    setPlayers("c", 100, 100);
    load("LEAST_FULL");
    for (int i = 0; i < 10; i++) {
      Player player = player();
      assertEquals("A", join(player));
      when(player.isActive()).thenReturn(false);
    }
  }

  @Test
  void noticesServersThatStopAndStart() throws IOException {
    setPlayers("b", 100, 100);
    setPlayers("c", 100, 100);
    load("LEAST_FULL");
    assertEquals("A", join(player()));

    setOffline("A");
    setPlayers("b", 10, 100);
    advance(2000);
    assertEquals("b", join(player()));

    setPlayers("A", 0, 100);
    advance(2000);
    assertEquals("A", join(player()));
  }

  @Test
  void keepsServerFromVelocityIfAllAreOffline() throws IOException {
    List.of("A", "b", "c").forEach(this::setOffline);
    load("RANDOM");

    assertEquals("hub", join(player()));
  }

  @Test
  void keepsServerOfForcedHost() throws IOException {
    load("RANDOM");
    Player player = player();
    when(player.getVirtualHost()).thenReturn(
        Optional.of(InetSocketAddress.createUnresolved("Games.example.com", 25565)));

    assertEquals("hub", join(player));
  }

  @Test
  void triesOtherServersIfOneRefuses() throws IOException {
    load("RANDOM");
    Player player = player();

    String first = join(player);
    String second = kick(player, first);
    String third = kick(player, second);

    assertEquals(Set.of("A", "b", "c"), Set.of(first, second, third));
    assertNull(kick(player, third));
  }

  @Test
  void ignoresKicksAfterJoining() throws IOException {
    load("RANDOM");
    Player player = player();
    String joined = join(player);
    arrive(player);

    assertNull(kick(player, joined));
  }

  @Test
  void ignoresKicksFromServersOfPlugins() throws IOException {
    load("RANDOM");
    Player player = player();
    join(player);

    assertNull(kick(player, "hub"));
  }
}
