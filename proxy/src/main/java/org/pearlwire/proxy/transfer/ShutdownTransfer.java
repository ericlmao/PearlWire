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

package org.pearlwire.proxy.transfer;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.protocol.StateRegistry;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.proxy.config.PearlWireConfiguration;
import org.pearlwire.proxy.config.QueueConfiguration;
import org.pearlwire.proxy.config.ShutdownTransferConfiguration;

/**
 * Sends players to other proxies when this one shuts down. To know which proxies are running, each
 * one announces itself every few seconds.
 *
 * <p>Everything that uses the {@link ProxyRegistry} runs on one thread, so nothing else has to wait
 * for Redis while the proxy is running.
 */
public final class ShutdownTransfer {

  private static final Logger logger = LogManager.getLogger(ShutdownTransfer.class);

  private static final Duration INTERVAL = Duration.ofSeconds(2);
  // Leaves room for an attempt that times out
  private static final Duration EXPIRY = Duration.ofSeconds(8);
  private static final Duration SEARCH_TIMEOUT = Duration.ofSeconds(5);
  // How long clients can take to leave after the proxy has told them to
  private static final Duration LEAVE_TIMEOUT = Duration.ofSeconds(5);

  private final VelocityServer server;
  private final ScheduledExecutorService worker;
  private final Function<QueueConfiguration.Redis, ProxyRegistry> registryFactory;
  private final Duration leaveTimeout;
  private volatile boolean isClosed;

  // Only used by the worker
  private @Nullable Settings settings;
  private @Nullable ProxyRegistry registry;
  private @Nullable Future<?> task;
  private boolean isAnnounced;
  private boolean isFailing;

  /**
   * Creates the service. It does nothing until {@link #reload()}.
   *
   * @param server the proxy
   */
  public ShutdownTransfer(VelocityServer server) {
    this(server,
        Executors.newSingleThreadScheduledExecutor(new ThreadFactoryBuilder()
            .setNameFormat("PearlWire - Shutdown Transfer").setDaemon(true).build()),
        redis -> new RedisProxyRegistry(redis, EXPIRY), LEAVE_TIMEOUT);
  }

  ShutdownTransfer(VelocityServer server, ScheduledExecutorService worker,
      Function<QueueConfiguration.Redis, ProxyRegistry> registryFactory, Duration leaveTimeout) {
    this.server = server;
    this.worker = worker;
    this.registryFactory = registryFactory;
    this.leaveTimeout = leaveTimeout;
  }

  /** Applies the configuration of the proxy when it starts and after the configuration changed. */
  public void reload() {
    PearlWireConfiguration configuration = this.server.getPearlWireConfiguration();
    Settings newSettings =
        new Settings(configuration.shutdownTransfer(), configuration.queue().redis());
    if (newSettings.transfer().enabled()) {
      if (!newSettings.redis().enabled()) {
        logger.warn("Players can't be sent to other proxies when this one shuts down because "
            + "queue.redis.enabled is false in pearlwire.toml.");
      } else if (newSettings.transfer().address() != null
          && !this.server.getConfiguration().isAcceptTransfers()) {
        logger.warn("Other proxies can't send players to this one when they shut down because "
            + "accepts-transfers is false in velocity.toml.");
      }
    }
    execute(() -> apply(newSettings));
  }

  private void apply(Settings newSettings) {
    if (this.isClosed || newSettings.equals(this.settings)) {
      return;
    }
    this.settings = newSettings;
    if (this.task != null) {
      this.task.cancel(false);
      this.task = null;
    }
    closeRegistry();
    this.isFailing = false;
    if (newSettings.transfer().enabled() && newSettings.redis().enabled()) {
      this.registry = this.registryFactory.apply(newSettings.redis());
      this.task = this.worker.scheduleWithFixedDelay(() -> run(this::announce), 0,
          INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
    }
  }

  private void closeRegistry() {
    if (this.registry == null) {
      return;
    }
    try (ProxyRegistry old = this.registry) {
      this.registry = null;
      if (this.isAnnounced) {
        this.isAnnounced = false;
        old.withdraw();
      }
    }
  }

  private void announce() {
    if (this.registry == null || this.settings == null) {
      return;
    }
    InetSocketAddress address = this.settings.transfer().address();
    if (address != null && !this.isClosed && this.server.getConfiguration().isAcceptTransfers()) {
      // Even if this fails, Redis may have received it
      this.isAnnounced = true;
      this.registry.announce(new ProxyInfo(address, this.server.getPlayerCount()));
    } else if (this.isAnnounced) {
      this.registry.withdraw();
      this.isAnnounced = false;
    }
    if (this.isFailing) {
      this.isFailing = false;
      logger.info("This proxy is connected to the other proxies again.");
    }
  }

  private void execute(Runnable operation) {
    try {
      this.worker.execute(() -> run(operation));
    } catch (RejectedExecutionException e) {
      logger.debug("The players have already been sent to other proxies", e);
    }
  }

  private void run(Runnable operation) {
    try {
      operation.run();
    } catch (RuntimeException e) {
      if (!this.isFailing) {
        this.isFailing = true;
        logger.error("Unable to share the state of this proxy through Redis. Players can't be sent "
            + "to other proxies until this works.", e);
      }
    }
  }

  /** Stops other proxies from sending players to this one. It no longer accepts connections. */
  public void close() {
    this.isClosed = true;
    execute(this::announce);
  }

  /**
   * Sends players to the other proxies, and disconnects those who can't be sent. This blocks until
   * the players have left or their clients took too long.
   *
   * @param players the players
   * @param reason why players are disconnected
   */
  public void evacuate(Collection<ConnectedPlayer> players, Component reason) {
    Targets targets = new Targets(players.isEmpty() ? List.of() : findOthers());
    List<ConnectedPlayer> leaving = new ArrayList<>();
    for (ConnectedPlayer player : players) {
      if (targets.isEmpty() || !canTransfer(player)) {
        player.disconnect(reason);
      } else {
        leaving.add(player);
        player.transfer(targets.next()).whenComplete((isSent, failure) -> {
          if (failure != null || !isSent) {
            player.disconnect(reason);
          }
        });
      }
    }

    if (!leaving.isEmpty()) {
      logger.info("Sending {} players to other proxies...", leaving.size());
      await(CompletableFuture.allOf(leaving.stream()
          .map(ConnectedPlayer::getTeardownFuture)
          .toArray(CompletableFuture[]::new)), this.leaveTimeout);
      leaving.stream()
          .filter(player -> !player.getTeardownFuture().isDone())
          .forEach(player -> player.disconnect(reason));
    }

    execute(this::closeRegistry);
    this.worker.shutdown();
  }

  private List<ProxyInfo> findOthers() {
    List<ProxyInfo> others = await(CompletableFuture.supplyAsync(
        () -> this.registry == null ? List.of() : this.registry.findOthers(), this.worker),
        SEARCH_TIMEOUT);
    return others != null ? others : List.of();
  }

  private static <T> @Nullable T await(CompletableFuture<T> future, Duration timeout) {
    try {
      return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException e) {
      logger.error("An error occurred while sending players to other proxies", e.getCause());
    } catch (TimeoutException e) {
      logger.warn("Sending players to other proxies took too long.");
    }
    return null;
  }

  private static boolean canTransfer(ConnectedPlayer player) {
    StateRegistry state = player.getConnection().getState();
    return player.getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_1_20_5)
        && (state == StateRegistry.PLAY || state == StateRegistry.CONFIG);
  }

  /**
   * The settings that the worker uses.
   *
   * @param transfer the {@code shutdown-transfer} section
   * @param redis the {@code queue.redis} section
   */
  private record Settings(ShutdownTransferConfiguration transfer, QueueConfiguration.Redis redis) {
  }

  /** Spreads players over proxies, so that the emptiest ones fill up first. */
  private static final class Targets {

    private final List<ProxyInfo> proxies;
    private final int[] players;

    private Targets(List<ProxyInfo> proxies) {
      this.proxies = proxies;
      this.players = proxies.stream().mapToInt(ProxyInfo::players).toArray();
    }

    private boolean isEmpty() {
      return this.proxies.isEmpty();
    }

    private InetSocketAddress next() {
      int emptiest = 0;
      for (int i = 1; i < this.players.length; i++) {
        if (this.players[i] < this.players[emptiest]) {
          emptiest = i;
        }
      }
      this.players[emptiest]++;
      return this.proxies.get(emptiest).address();
    }
  }
}
