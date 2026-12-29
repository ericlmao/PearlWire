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

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.PingOptions;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.plugin.virtual.VelocityVirtualPlugin;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.proxy.config.ServerNotifierConfiguration;

/**
 * Pings the servers and tells players with a permission when one goes offline or comes online.
 */
public final class ServerNotifier {

  /** The permission that players need to get the messages. */
  static final String PERMISSION = "pearlwire.server-notifier";

  private static final Logger logger = LogManager.getLogger(ServerNotifier.class);
  private static final Duration TIMEOUT = Duration.ofSeconds(3);

  private final VelocityServer server;
  // A server that gets another address counts as a new one
  private final Map<ServerInfo, ServerState> states = new ConcurrentHashMap<>();
  private @Nullable ScheduledTask task;

  /**
   * Creates the notifier. It does nothing until {@link #reload()}.
   *
   * @param server the proxy
   */
  public ServerNotifier(VelocityServer server) {
    this.server = server;
  }

  /** Applies the configuration of the proxy when it starts and after the configuration changed. */
  public synchronized void reload() {
    if (this.task != null) {
      this.task.cancel();
      this.task = null;
    }

    ServerNotifierConfiguration configuration =
        this.server.getPearlWireConfiguration().serverNotifier();
    if (configuration.enabled()) {
      this.task = this.server.getScheduler()
          .buildTask(VelocityVirtualPlugin.INSTANCE, () -> check(configuration))
          .repeat(configuration.checkInterval().toMillis(), TimeUnit.MILLISECONDS)
          .schedule();
    } else {
      this.states.clear();
    }
  }

  /**
   * Pings all servers.
   *
   * @param configuration the settings
   */
  void check(ServerNotifierConfiguration configuration) {
    Collection<RegisteredServer> servers = this.server.getAllServers();
    this.states.keySet().retainAll(
        servers.stream().map(RegisteredServer::getServerInfo).collect(Collectors.toSet()));
    for (RegisteredServer registered : servers) {
      ServerState state =
          this.states.computeIfAbsent(registered.getServerInfo(), info -> new ServerState());
      if (state.isChecking.compareAndSet(false, true)) {
        // The timeout of the ping itself doesn't cover every failure
        registered.ping(PingOptions.builder().timeout(TIMEOUT).build())
            .orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
            .whenComplete((ping, failure) ->
                onResult(registered.getServerInfo(), state, failure == null, configuration));
      }
    }
  }

  private void onResult(ServerInfo info, ServerState state, boolean online,
      ServerNotifierConfiguration configuration) {
    try {
      // The server may have been removed in the meantime
      if (state.update(online, configuration.failedChecks()) && this.states.get(info) == state) {
        send(online ? configuration.onlineMessage() : configuration.offlineMessage(),
            info.getName());
      }
    } catch (RuntimeException e) {
      logger.error("Unable to tell players that the status of {} has changed", info.getName(), e);
    } finally {
      state.isChecking.set(false);
    }
  }

  private void send(String message, String serverName) {
    if (message.isEmpty()) {
      return;
    }
    Component component = MiniMessage.miniMessage()
        .deserialize(message, Placeholder.unparsed("server", serverName));
    for (Player player : this.server.getAllPlayers()) {
      if (player.hasPermission(PERMISSION)) {
        player.sendMessage(component);
      }
    }
  }

  /** What is known about a server. Only the current check uses the fields that are not final. */
  private static final class ServerState {

    private final AtomicBoolean isChecking = new AtomicBoolean();
    // Null until the first result, which nobody is told about
    private @Nullable Boolean online;
    private int failedChecks;

    /**
     * Adds the result of a check.
     *
     * @param success whether the server has answered
     * @param maxFailedChecks how many checks in a row have to fail before the server is offline
     * @return whether the server went offline or came online
     */
    private boolean update(boolean success, int maxFailedChecks) {
      this.failedChecks = success ? 0 : this.failedChecks + 1;
      if (!success && this.failedChecks < maxFailedChecks) {
        return false;
      }
      boolean changed = this.online != null && this.online != success;
      this.online = success;
      return changed;
    }
  }
}
