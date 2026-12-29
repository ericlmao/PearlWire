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

import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.plugin.virtual.VelocityVirtualPlugin;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.proxy.config.LoadBalancingConfiguration;
import org.pearlwire.proxy.config.LoadBalancingConfiguration.Strategy;

/**
 * Spreads the players who join the proxy over several servers.
 */
public final class LoadBalancer {

  private static final Logger logger = LogManager.getLogger(LoadBalancer.class);

  // The monitor decides which servers are due for a ping
  private static final Duration REFRESH_INTERVAL = Duration.ofMillis(500);

  private final VelocityServer server;
  private final LongSupplier clock;
  private final ServerMonitor monitor;
  private volatile @Nullable LoadBalancingConfiguration configuration;

  // Guarded by this
  private final Map<Player, Join> joins = new HashMap<>();

  /**
   * Creates the load balancer. It does nothing until {@link #start()}.
   *
   * @param server the proxy
   */
  public LoadBalancer(VelocityServer server) {
    this(server, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
  }

  LoadBalancer(VelocityServer server, LongSupplier clock) {
    this.server = server;
    this.clock = clock;
    this.monitor = new ServerMonitor(server, clock);
  }

  /** Starts to ping the servers and to send players to them. */
  public void start() {
    reload();
    // Plugins run later, so they can still choose another server
    this.server.getEventManager().register(VelocityVirtualPlugin.INSTANCE,
        PlayerChooseInitialServerEvent.class, PostOrder.FIRST, this::onChooseInitialServer);
    this.server.getEventManager().register(VelocityVirtualPlugin.INSTANCE,
        KickedFromServerEvent.class, PostOrder.FIRST, this::onKick);
    this.server.getEventManager().register(VelocityVirtualPlugin.INSTANCE,
        ServerPostConnectEvent.class, this::onServerJoin);
    this.server.getScheduler().buildTask(VelocityVirtualPlugin.INSTANCE, this::refresh)
        .repeat(REFRESH_INTERVAL).schedule();
  }

  /** Applies the configuration of the proxy after it has changed. */
  public void reload() {
    LoadBalancingConfiguration newConfiguration =
        this.server.getPearlWireConfiguration().loadBalancing();
    for (String name : newConfiguration.servers()) {
      if (this.server.getServer(name).isEmpty()) {
        logger.warn("load-balancing.servers contains \"{}\", but there is no such server.", name);
      }
    }
    this.configuration = newConfiguration;
    refresh();
  }

  void refresh() {
    this.monitor.refresh(configuration().servers());
    removeOldJoins();
  }

  private LoadBalancingConfiguration configuration() {
    LoadBalancingConfiguration current = this.configuration;
    if (current == null) {
      throw new IllegalStateException("The load balancer has not started");
    }
    return current;
  }

  void onChooseInitialServer(PlayerChooseInitialServerEvent event) {
    if (!usesForcedHost(event.getPlayer())) {
      choose(event.getPlayer(), new HashSet<>()).ifPresent(event::setInitialServer);
    }
  }

  private boolean usesForcedHost(Player player) {
    String host = player.getVirtualHost().map(InetSocketAddress::getHostString).orElse("")
        .toLowerCase(Locale.ROOT);
    return !this.server.getConfiguration().getForcedHosts().getOrDefault(host, List.of())
        .isEmpty();
  }

  /** Tries the next server if a player could not join the one that was chosen for them. */
  synchronized void onKick(KickedFromServerEvent event) {
    Join join = this.joins.get(event.getPlayer());
    if (join != null && !join.hasArrived() && join.server().equals(nameOf(event.getServer()))) {
      this.joins.remove(event.getPlayer());
      choose(event.getPlayer(), join.tried()).ifPresent(next ->
          event.setResult(KickedFromServerEvent.RedirectPlayer.create(next)));
    }
  }

  synchronized void onServerJoin(ServerPostConnectEvent event) {
    this.joins.computeIfPresent(event.getPlayer(), (player, join) ->
        join.hasArrived() ? join : join.arrive(this.clock.getAsLong()));
  }

  /**
   * Chooses a server for a player who joins.
   *
   * @param player the player
   * @param tried the servers the player could not join, to which this adds the chosen one
   * @return the server, or empty if no other server is online
   */
  private synchronized Optional<RegisteredServer> choose(Player player, Set<String> tried) {
    LoadBalancingConfiguration settings = configuration();
    List<ServerCapacity> online = new ArrayList<>(this.monitor.findOnline(
        settings.servers().stream().filter(name -> !tried.contains(name)).toList(), Map.of()));
    // Also decides between servers that are equally full
    Collections.shuffle(online);
    Optional<ServerCapacity> chosen = settings.strategy() == Strategy.RANDOM
        ? online.stream().findFirst() : findLeastFull(online);

    return chosen.map(ServerCapacity::name).flatMap(name -> {
      tried.add(name);
      this.joins.put(player, new Join(name, tried, null));
      return this.server.getServer(name);
    });
  }

  private Optional<ServerCapacity> findLeastFull(List<ServerCapacity> servers) {
    List<ServerCapacity> current = servers.stream()
        .map(server -> new ServerCapacity(server.name(), server.players() + countJoins(server),
            server.maxPlayers(), server.age()))
        .toList();
    // Servers can hide how many players fit on them
    boolean areLimitsKnown =
        current.stream().allMatch(server -> server.maxPlayers() != Integer.MAX_VALUE);
    return current.stream().min(
        Comparator.comparing((ServerCapacity server) -> server.players() >= server.maxPlayers())
            .thenComparingDouble(server -> areLimitsKnown
                ? (double) server.players() / Math.max(1, server.maxPlayers())
                : server.players()));
  }

  /** Counts the players who were sent to a server, but were not on it when it was pinged. */
  private int countJoins(ServerCapacity server) {
    long pinged = this.clock.getAsLong() - server.age();
    return (int) this.joins.entrySet().stream()
        .filter(entry -> entry.getKey().isActive())
        .map(Map.Entry::getValue)
        .filter(join -> join.server().equals(server.name())
            && (join.arrived() == null || join.arrived() >= pinged))
        .count();
  }

  private synchronized void removeOldJoins() {
    long oldest = this.clock.getAsLong() - ServerMonitor.MAX_AGE.toMillis();
    this.joins.entrySet().removeIf(entry -> {
      Long arrived = entry.getValue().arrived();
      return !entry.getKey().isActive() || (arrived != null && arrived < oldest);
    });
  }

  private static String nameOf(RegisteredServer server) {
    return server.getServerInfo().getName().toLowerCase(Locale.ROOT);
  }

  /**
   * The way of a player who joins the proxy.
   *
   * @param server the name of the server that was chosen for them
   * @param tried the names of all servers that were chosen for them so far
   * @param arrived when they arrived on a server, or {@code null} if they have not yet
   */
  private record Join(String server, Set<String> tried, @Nullable Long arrived) {

    private boolean hasArrived() {
      return this.arrived != null;
    }

    private Join arrive(long time) {
      return new Join(this.server, this.tried, time);
    }
  }
}
