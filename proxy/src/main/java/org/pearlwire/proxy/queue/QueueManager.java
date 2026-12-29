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

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.network.ProtocolState;
import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.util.ConnectionRequestResults;
import com.velocitypowered.proxy.protocol.packet.DisconnectPacket;
import com.velocitypowered.proxy.util.TranslatableMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.proxy.config.QueueConfiguration;
import org.pearlwire.proxy.queue.store.Dispatch;
import org.pearlwire.proxy.queue.store.LocalQueueStore;
import org.pearlwire.proxy.queue.store.QueueEntry;
import org.pearlwire.proxy.queue.store.QueueListing;
import org.pearlwire.proxy.queue.store.QueueMember;
import org.pearlwire.proxy.queue.store.QueueSnapshot;
import org.pearlwire.proxy.queue.store.QueueStore;
import org.pearlwire.proxy.queue.store.QueueStoreException;
import org.pearlwire.proxy.queue.store.RedisQueueStore;
import org.pearlwire.proxy.server.ServerCapacity;
import org.pearlwire.proxy.server.ServerMonitor;

/**
 * Lets players queue for servers and sends them when it is their turn.
 *
 * <p>Everything that uses the {@link QueueStore} runs on one thread, so operations keep their order
 * and nothing else has to wait for Redis.
 */
public final class QueueManager {

  private static final Logger logger = LogManager.getLogger(QueueManager.class);
  private static final PlainTextComponentSerializer PLAIN_TEXT =
      PlainTextComponentSerializer.builder().flattener(TranslatableMapper.FLATTENER).build();

  private static final String CONNECTION_LOST = "velocity.error.internal-server-connection-error";

  private static final Duration TICK_INTERVAL = Duration.ofMillis(250);
  private static final Duration SYNC_INTERVAL = Duration.ofSeconds(1);
  private static final Duration RECONNECT_INTERVAL = Duration.ofSeconds(5);
  // How long to wait if a player is not ready to connect
  private static final Duration BUSY_DELAY = Duration.ofSeconds(2);
  private static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(5);

  private final VelocityServer server;
  private final ScheduledExecutorService worker;
  private final LongSupplier clock;
  private final Function<QueueConfiguration, QueueStore> storeFactory;
  private final ServerMonitor monitor;
  private final QueueCommands commands;
  private final Map<UUID, QueueSession> sessions = new ConcurrentHashMap<>();
  private volatile @Nullable QueueConfiguration configuration;

  // Only used by the worker
  private final Map<UUID, QueueEntry> entries = new HashMap<>();
  private Set<String> paused = Set.of();
  private @Nullable QueueConfiguration storeConfiguration;
  private @Nullable QueueStore store;
  private boolean isNewStore;
  // Whether the players of this proxy have to be restored after the store has lost data
  private boolean isRestoring;
  // Whether queues may have been removed from the configuration
  private boolean isReloaded;
  private boolean available;
  private long nextSync;
  private long nextUpdate;

  /**
   * Creates the manager. It does nothing until {@link #start()}.
   *
   * @param server the proxy
   */
  public QueueManager(VelocityServer server) {
    this(server,
        Executors.newSingleThreadScheduledExecutor(new ThreadFactoryBuilder()
            .setNameFormat("PearlWire - Server Queue").setDaemon(true).build()),
        () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()), null);
  }

  QueueManager(VelocityServer server, ScheduledExecutorService worker, LongSupplier clock,
      @Nullable Function<QueueConfiguration, QueueStore> storeFactory) {
    this.server = server;
    this.worker = worker;
    this.clock = clock;
    this.storeFactory = storeFactory != null ? storeFactory : settings -> settings.redis().enabled()
        ? new RedisQueueStore(settings.redis()) : new LocalQueueStore(clock);
    this.monitor = new ServerMonitor(server, clock);
    this.commands = new QueueCommands(server, this);
  }

  /** Starts the queues. The plugins have registered their commands and servers by then. */
  public void start() {
    reload();
    new QueueListener(this).register(this.server);
    this.worker.scheduleWithFixedDelay(() -> run(this::tick), TICK_INTERVAL.toMillis(),
        TICK_INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
  }

  /** Applies the configuration of the proxy after it has changed. */
  public void reload() {
    QueueConfiguration newConfiguration = this.server.getPearlWireConfiguration().queue();
    this.configuration = newConfiguration;
    this.commands.reload(newConfiguration);
    this.worker.execute(() -> run(() -> reloadStore(newConfiguration)));
  }

  /** Stops the queues. With Redis, players keep their place until they join another proxy. */
  public void shutdown() {
    this.worker.execute(() -> run(() -> {
      if (this.store != null) {
        QueueStore oldStore = this.store;
        this.store = null;
        oldStore.shutdown(configuration().reconnectGrace());
      }
    }));
    this.worker.shutdown();
    try {
      if (!this.worker.awaitTermination(SHUTDOWN_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
        logger.warn("The server queues took too long to shut down.");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  QueueConfiguration configuration() {
    QueueConfiguration current = this.configuration;
    if (current == null) {
      throw new IllegalStateException("The queues have not started");
    }
    return current;
  }

  /**
   * Finds a queue.
   *
   * @param name the name of a group or server
   * @return the queue, or empty if it doesn't exist
   */
  public Optional<ServerQueue> findQueue(String name) {
    String id = name.toLowerCase(Locale.ROOT);
    List<String> group = configuration().groups().get(id);
    if (group != null) {
      return Optional.of(new ServerQueue(id, id, group));
    }
    return this.server.getServer(name).map(QueueManager::toQueue);
  }

  /**
   * Returns all queues.
   *
   * @return the queues, sorted by name
   */
  public List<ServerQueue> queues() {
    Map<String, ServerQueue> queues = new TreeMap<>();
    this.server.getAllServers().stream().map(QueueManager::toQueue)
        .forEach(queue -> queues.put(queue.id(), queue));
    configuration().groups()
        .forEach((id, servers) -> queues.put(id, new ServerQueue(id, id, servers)));
    return List.copyOf(queues.values());
  }

  /**
   * Returns the queues that someone may join.
   *
   * @param source who to check
   * @return the queues, sorted by name
   */
  public List<ServerQueue> joinableQueues(CommandSource source) {
    return queues().stream().filter(queue -> canJoin(source, queue.id())).toList();
  }

  /**
   * Checks if someone may join a queue.
   *
   * @param source who to check
   * @param queue the ID of the queue
   * @return whether they may join the queue
   */
  public boolean canJoin(CommandSource source, String queue) {
    return QueuePermissions.canJoin(source, queue, configuration());
  }

  private static ServerQueue toQueue(RegisteredServer server) {
    String name = server.getServerInfo().getName();
    String id = name.toLowerCase(Locale.ROOT);
    return new ServerQueue(id, name, List.of(id));
  }

  /**
   * Adds a player to a queue and tells them about it.
   *
   * @param player the player
   * @param queue the name of the queue
   */
  public void join(Player player, String queue) {
    this.worker.execute(() -> run(player, () -> joinIfAllowed(player, queue, false)));
  }

  /**
   * Removes a player from their queue and tells them about it.
   *
   * @param player the player
   */
  public void leave(Player player) {
    this.worker.execute(() -> run(player, () -> {
      QueueEntry entry = entryOf(player);
      if (entry == null) {
        send(player, QueueMessage.NOT_QUEUED);
        return;
      }
      remove(entry, QueueMessage.LEFT, describe(entry));
    }));
  }

  /**
   * Tells a player their place in the queue.
   *
   * @param player the player
   * @return whether the player is in a queue
   */
  public CompletableFuture<Boolean> sendPosition(Player player) {
    return CompletableFuture.supplyAsync(() -> {
      QueueEntry entry = entryOf(player);
      if (entry != null) {
        send(player, QueueMessage.POSITION, describe(entry));
      }
      return entry != null;
    }, this.worker);
  }

  /**
   * Adds a player to a queue, even if they may not join it themselves.
   *
   * @param player the player
   * @param queue the queue
   * @return completes when the player is in the queue
   */
  public CompletableFuture<Void> add(Player player, ServerQueue queue) {
    return submit(() -> {
      if (player.isActive()) {
        enqueue(player, queue);
      }
      return null;
    });
  }

  /**
   * Removes a player of any proxy from their queue.
   *
   * @param name the name of the player
   * @return the queue, or empty if the player is not in one
   */
  public CompletableFuture<Optional<String>> kick(String name) {
    return submit(() -> openStore().kick(name));
  }

  /**
   * Pauses or resumes a queue on all proxies.
   *
   * @param queue the ID of the queue
   * @param pause whether to pause it
   * @return completes when it is done
   */
  public CompletableFuture<Void> setPaused(String queue, boolean pause) {
    return submit(() -> {
      openStore().setPaused(queue, pause);
      return null;
    });
  }

  /**
   * Lists the players in the queues of all proxies.
   *
   * @param queues the queues
   * @param limit the most names per queue
   * @return the queues that are paused or have players
   */
  public CompletableFuture<List<Listing>> list(List<ServerQueue> queues, int limit) {
    return submit(() -> {
      List<Listing> listings = new ArrayList<>();
      for (ServerQueue queue : queues) {
        QueueListing players = openStore().list(queue.id(), limit);
        boolean isPaused = this.paused.contains(queue.id());
        if (isPaused || players.size() > 0) {
          listings.add(new Listing(queue, isPaused, players));
        }
      }
      return listings;
    });
  }

  /**
   * The players in a queue.
   *
   * @param queue the queue
   * @param paused whether the queue is paused
   * @param players the players
   */
  public record Listing(ServerQueue queue, boolean paused, QueueListing players) {
  }

  /**
   * Called when a player has joined a server.
   *
   * @param player the player
   */
  void onServerJoin(Player player) {
    this.worker.execute(() -> run(() -> {
      // The events of a player who left right away may arrive in the wrong order
      if (this.store == null || !player.isActive() || currentServer(player).isEmpty()) {
        return;
      }
      String current = currentServer(player).orElseThrow();
      QueueSession session = session(player);
      String target = session.takeRequeue();
      if (target == null) {
        target = configuration().waitingServers().get(current);
      }
      session.setMissedQueue(target);
      if (!this.available) {
        // The next sync does the rest
        return;
      }
      resume(session);
      QueueEntry entry = entryOf(player);
      if (entry != null && isOnServerOf(player, entry.queue())) {
        arrive(entry);
      }
      joinMissedQueue(session);
    }));
  }

  private void joinMissedQueue(QueueSession session) {
    String queue = session.missedQueue();
    if (queue != null) {
      if (entryOf(session.player()) == null) {
        joinIfAllowed(session.player(), queue, true);
      }
      session.setMissedQueue(null);
    }
  }

  /**
   * Called when a server has kicked a player who was playing on it.
   *
   * @param player the player
   * @param kickedFrom the server
   * @param reason the reason, or {@code null} if the connection was lost
   */
  void onKick(Player player, RegisteredServer kickedFrom, @Nullable Component reason) {
    QueueConfiguration settings = configuration();
    if (!settings.enabled() || !player.isActive()) {
      return;
    }
    session(player).setKicked(true);
    if (!settings.requeueOnKick()) {
      return;
    }
    // The proxy uses this message if a server closes the connection without a reason
    boolean isLost = reason == null || (reason instanceof TranslatableComponent translatable
        && translatable.key().equals(CONNECTION_LOST));
    String text = plainText(reason);
    if (!isLost && (containsAny(text, settings.removalReasons())
        || (!settings.requeueReasons().isEmpty()
        && !containsAny(text, settings.requeueReasons())))) {
      return;
    }
    String name = kickedFrom.getServerInfo().getName().toLowerCase(Locale.ROOT);
    String queue = settings.groups().entrySet().stream()
        .filter(group -> group.getValue().contains(name))
        .map(Map.Entry::getKey)
        .min(Comparator.naturalOrder())
        .orElse(name);
    session(player).setRequeue(queue);
  }

  /**
   * Called when a player has disconnected from the proxy.
   *
   * @param player the player
   */
  void onDisconnect(Player player) {
    this.worker.execute(() -> run(() -> {
      QueueSession session = this.sessions.get(player.getUniqueId());
      // The player may have connected again already
      if (session == null || session.player() != player) {
        return;
      }
      this.sessions.remove(player.getUniqueId());
      QueueEntry entry = this.entries.remove(player.getUniqueId());
      if (entry != null && this.available && entry.session().equals(session.id())) {
        openStore().disconnect(entry.id(), entry.session(), configuration().reconnectGrace());
      }
    }));
  }

  private void reloadStore(QueueConfiguration settings) {
    this.isReloaded = true;
    QueueConfiguration old = this.storeConfiguration;
    if (old != null && old.enabled() == settings.enabled() && old.redis().equals(settings.redis())) {
      if (this.available) {
        sync();
      }
      return;
    }
    this.storeConfiguration = settings;

    if (this.store != null) {
      try {
        for (QueueEntry entry : this.entries.values()) {
          this.store.leave(entry.id(), entry.session());
        }
        this.store.shutdown(settings.reconnectGrace());
      } catch (QueueStoreException e) {
        logger.warn("Unable to remove the players from the old queues: {}", e.getMessage());
        this.store.close();
      }
    }
    this.store = settings.enabled() ? this.storeFactory.apply(settings) : null;
    this.isNewStore = true;
    this.isRestoring = false;
    this.paused = Set.of();
    this.available = this.store != null;
    this.nextSync = this.clock.getAsLong();
    if (this.store != null) {
      // This also adds the players of the old store
      sync();
      return;
    }
    for (QueueEntry entry : this.entries.values()) {
      QueueSession session = this.sessions.get(entry.id());
      if (session != null) {
        send(session.player(), QueueMessage.REMOVED, describe(entry));
      }
    }
    this.entries.clear();
  }

  void tick() {
    if (this.store == null || this.server.isShuttingDown()) {
      return;
    }
    long now = this.clock.getAsLong();
    if (now >= this.nextSync) {
      this.nextSync = now + SYNC_INTERVAL.toMillis();
      run(this::sync);
    }
    if (now >= this.nextUpdate) {
      this.nextUpdate = now + SYNC_INTERVAL.toMillis();
      sendPositions();
    }
    if (this.available) {
      Set<String> queues = this.entries.values().stream().map(QueueEntry::queue)
          .collect(Collectors.toSet());
      for (String queue : queues) {
        dispatch(queue);
      }
    }
  }

  /** Updates the entries of this proxy from the store, and repairs what doesn't match. */
  private void sync() {
    QueueStore current = openStoreForSync();
    Duration grace = configuration().reconnectGrace();
    QueueSnapshot snapshot = current.sync(grace);
    if (!this.available) {
      this.available = true;
      logger.info("The server queues are available again.");
    }
    this.isRestoring |= snapshot.isLost() || (this.isNewStore && !this.entries.isEmpty());
    if (this.isRestoring) {
      // If this fails, the next sync tries again
      restore(current, snapshot);
      snapshot = current.sync(grace);
    }
    this.isRestoring = false;
    this.isNewStore = false;
    this.paused = snapshot.paused();

    Map<UUID, QueueEntry> found = new HashMap<>();
    for (QueueEntry entry : snapshot.entries()) {
      QueueSession session = this.sessions.get(entry.id());
      if (session == null || !session.id().equals(entry.session())) {
        // The player left while the store was not available
        current.disconnect(entry.id(), entry.session(), grace);
      } else {
        found.put(entry.id(), entry);
        if (!this.entries.containsKey(entry.id())) {
          // The player joined, but the store took too long to answer
          send(session.player(), QueueMessage.JOINED, describe(entry));
        }
      }
    }
    for (QueueEntry entry : this.entries.values()) {
      QueueSession session = this.sessions.get(entry.id());
      if (found.containsKey(entry.id()) || session == null
          || !session.id().equals(entry.session())) {
        continue;
      }
      // Another proxy marked the player as away because this one didn't respond, or an admin
      // removed them
      if (current.resume(entry.id(), entry.session(), false).isPresent()) {
        found.put(entry.id(), entry);
      } else {
        send(session.player(), QueueMessage.REMOVED, describe(entry));
      }
    }
    this.entries.clear();
    this.entries.putAll(found);

    if (this.isReloaded) {
      found.values().stream().filter(entry -> findQueue(entry.queue()).isEmpty())
          .forEach(entry -> remove(entry, QueueMessage.REMOVED, describe(entry)));
      this.isReloaded = false;
    }
    // The store may not have been available when a player reached a server
    List.copyOf(this.entries.values()).forEach(this::settle);
    for (QueueSession session : this.sessions.values()) {
      if (session.player().isActive() && currentServer(session.player()).isPresent()) {
        resume(session);
        joinMissedQueue(session);
      }
    }
  }

  /** Adds the players of this proxy to a store that has lost them or is new. */
  private void restore(QueueStore current, QueueSnapshot snapshot) {
    boolean isLost = !this.isNewStore;
    if (isLost) {
      logger.warn("Redis has lost data. Restoring the players of this proxy in the server queues.");
      snapshot.paused().stream().filter(queue -> !this.paused.contains(queue))
          .forEach(queue -> current.setPaused(queue, false));
      this.paused.forEach(queue -> current.setPaused(queue, true));
      // Players who have left the queue since. Those who have disconnected keep their place.
      snapshot.entries().stream().filter(entry -> !this.entries.containsKey(entry.id()))
          .filter(entry -> {
            QueueSession session = this.sessions.get(entry.id());
            return session != null && session.id().equals(entry.session());
          })
          .forEach(entry -> current.leave(entry.id(), entry.session()));
    }
    List<QueueEntry> members = this.entries.values().stream()
        .sorted(Comparator.comparingLong(QueueEntry::sequence)).toList();
    for (QueueEntry entry : members) {
      QueueSession session = this.sessions.get(entry.id());
      if (session != null && session.id().equals(entry.session())) {
        current.join(toMember(session, entry.queue()),
            isLost ? OptionalLong.of(entry.sequence()) : OptionalLong.empty());
        session.setBusyUntil(0);
      }
    }
  }

  private void settle(QueueEntry entry) {
    QueueSession session = this.sessions.get(entry.id());
    if (session.isConnecting()) {
      return;
    }
    if (isOnServerOf(session.player(), entry.queue())) {
      arrive(entry);
    } else if (entry.sending()) {
      openStore().fail(entry.id(), entry.session(), BUSY_DELAY, false);
    }
  }

  /** Returns a player to the place they had before they connected to this proxy. */
  private void resume(QueueSession session) {
    if (session.isResumed()) {
      return;
    }
    Player player = session.player();
    if (entryOf(player) == null) {
      Optional<String> queue = openStore().resume(player.getUniqueId(), session.id(), true);
      if (queue.isPresent()) {
        if (findQueue(queue.get()).isPresent()) {
          // The priority of the player may have changed
          QueueEntry entry = openStore().join(toMember(session, queue.get()), OptionalLong.empty());
          this.entries.put(entry.id(), entry);
          if (!isOnServerOf(player, entry.queue())) {
            send(player, QueueMessage.RESUMED, describe(entry));
          }
        } else {
          openStore().leave(player.getUniqueId(), session.id());
        }
      }
    }
    session.setResumed();
  }

  /**
   * Adds a player to a queue if they may join it.
   *
   * @param automatic whether the player did not ask for it, so they don't get to know if it fails
   */
  private void joinIfAllowed(Player player, String name, boolean automatic) {
    ServerQueue queue = findQueue(name).orElse(null);
    QueueMessage failure = null;
    TagResolver tags = Placeholder.unparsed("queue", name);
    if (!player.isActive()) {
      return;
    }
    if (queue == null) {
      failure = QueueMessage.UNKNOWN_QUEUE;
    } else {
      tags = Placeholder.component("queue", displayName(queue.id()));
      QueueEntry entry = entryOf(player);
      if (!QueuePermissions.canUse(player)
          || !QueuePermissions.canJoin(player, queue.id(), configuration())) {
        failure = QueueMessage.NO_PERMISSION;
      } else if (currentServer(player).filter(queue.servers()::contains).isPresent()) {
        failure = QueueMessage.ALREADY_CONNECTED;
      } else if (entry != null && entry.queue().equals(queue.id())) {
        failure = QueueMessage.ALREADY_QUEUED;
        tags = describe(entry);
      }
    }
    if (failure == null) {
      enqueue(player, queue);
    } else if (!automatic) {
      send(player, failure, tags);
    }
  }

  private void enqueue(Player player, ServerQueue queue) {
    QueueSession session = session(player);
    QueueEntry entry = openStore()
        .join(toMember(session, queue.id()), OptionalLong.empty());
    session.setResumed();
    session.setLastMessage(this.clock.getAsLong());
    this.entries.put(entry.id(), entry);
    send(player, QueueMessage.JOINED, describe(entry));
    dispatch(queue.id());
  }

  private QueueMember toMember(QueueSession session, String queue) {
    Player player = session.player();
    return new QueueMember(player.getUniqueId(), player.getUsername(), session.id(), queue,
        QueuePermissions.priority(player, queue, configuration().maxPriority()),
        QueuePermissions.ignoresFull(player, queue));
  }

  /** Sends the players of this proxy whose turn it is. */
  private void dispatch(String queue) {
    List<String> servers = serversOf(queue);
    this.monitor.refresh(servers);
    List<ServerCapacity> online =
        this.monitor.findOnline(servers, configuration().maxPlayers());
    if (!online.isEmpty()) {
      passOverBusyPlayers(queue);
    }
    while (!online.isEmpty() && !this.paused.contains(queue) && isAnyoneWaiting(queue)) {
      Optional<Dispatch> next = openStore().dispatch(queue, online,
          configuration().sendInterval(), connectTimeout().plusSeconds(5));
      if (next.isEmpty()) {
        return;
      }
      connect(queue, next.get());
    }
  }

  /**
   * Keeps the store from picking players who are switching servers, because everyone else would have
   * to wait for the next interval.
   */
  private void passOverBusyPlayers(String queue) {
    long now = this.clock.getAsLong();
    for (QueueEntry entry : this.entries.values()) {
      QueueSession session = this.sessions.get(entry.id());
      if (session != null && entry.queue().equals(queue) && !entry.sending()
          && now >= session.busyUntil()
          && (session.isConnecting() || currentServer(session.player()).isEmpty())) {
        openStore().fail(entry.id(), entry.session(), BUSY_DELAY, false);
        // A bit earlier, so that there is no gap
        session.setBusyUntil(now + BUSY_DELAY.minus(TICK_INTERVAL.multipliedBy(2)).toMillis());
      }
    }
  }

  private boolean isAnyoneWaiting(String queue) {
    return this.entries.values().stream()
        .anyMatch(entry -> entry.queue().equals(queue) && !entry.sending());
  }

  private Duration connectTimeout() {
    return Duration.ofMillis((long) this.server.getConfiguration().getConnectTimeout()
        + this.server.getConfiguration().getReadTimeout());
  }

  private void connect(String queue, Dispatch dispatch) {
    QueueEntry entry = this.entries.get(dispatch.player());
    QueueSession session = this.sessions.get(dispatch.player());
    if (entry == null || session == null) {
      // The next sync repairs this
      return;
    }
    this.entries.put(entry.id(), new QueueEntry(entry.id(), entry.session(), queue, true, 0,
        entry.size(), entry.sequence()));
    Player player = session.player();
    RegisteredServer target = this.server.getServer(dispatch.server()).orElse(null);
    if (isOnServerOf(player, queue)) {
      arrive(entry);
      return;
    }
    if (target == null || session.isConnecting() || currentServer(player).isEmpty()) {
      openStore().fail(entry.id(), entry.session(), BUSY_DELAY, false);
      return;
    }

    send(player, QueueMessage.SENDING, describe(entry), serverTag(target));
    session.setConnecting(true);
    session.setKicked(false);
    // This has no timeout, because players can take long to load a resource pack
    player.createConnectionRequest(target).connect()
        .whenCompleteAsync((result, failure) -> {
          session.setConnecting(false);
          run(() -> onConnect(session, queue, target, result, failure));
        }, this.worker);
  }

  private void onConnect(QueueSession session, String queue, RegisteredServer target,
      ConnectionRequestBuilder.@Nullable Result result, @Nullable Throwable failure) {
    Player player = session.player();
    ConnectionRequestBuilder.Status status = result == null ? null : result.getStatus();
    boolean connected = status == ConnectionRequestBuilder.Status.SUCCESS
        || status == ConnectionRequestBuilder.Status.ALREADY_CONNECTED;
    final boolean moved = !connected && !session.isKicked()
        && moveToFallback(player, target, result, failure);

    QueueConfiguration settings = configuration();
    Component reason = result == null ? null : result.getReasonComponent().orElse(null);
    boolean rejected = !connected && containsAny(plainText(reason), settings.removalReasons());
    QueueEntry entry = entryOf(player);
    if (entry == null || !entry.queue().equals(queue)) {
      // The player left the queue, or disconnected and would keep their place
      if (rejected && !this.sessions.containsKey(player.getUniqueId())) {
        openStore().leave(player.getUniqueId(), session.id());
      }
      return;
    }

    if (connected) {
      arrive(entry);
      return;
    }
    Component shownReason = reason != null ? reason
        : Component.translatable(CONNECTION_LOST);
    TagResolver tags = TagResolver.resolver(describe(entry), serverTag(target),
        Placeholder.component("reason", shownReason));
    if (rejected) {
      remove(entry, QueueMessage.REJECTED, tags);
      return;
    }

    boolean counts = status != ConnectionRequestBuilder.Status.CONNECTION_IN_PROGRESS;
    OptionalInt attempts = openStore().fail(entry.id(), entry.session(),
        counts ? settings.retryDelay() : BUSY_DELAY, counts);
    if (settings.maxAttempts() > 0 && attempts.orElse(0) >= settings.maxAttempts()) {
      remove(entry, QueueMessage.GAVE_UP, tags);
    } else if (counts && !moved) {
      send(player, QueueMessage.FAILED, tags);
    }
  }

  /**
   * Finds another server for a player if the connection failed after they had left their old one.
   * Since 1.20.2, this happens before the new server has accepted the player.
   *
   * @return whether the player is moved. They get a message about the failure then.
   */
  private static boolean moveToFallback(Player player, RegisteredServer target,
      ConnectionRequestBuilder.@Nullable Result result, @Nullable Throwable failure) {
    if (!(player instanceof ConnectedPlayer connectedPlayer)
        || (result != null
        && result.getStatus() != ConnectionRequestBuilder.Status.SERVER_DISCONNECTED)
        || connectedPlayer.getConnectedServer() != null) {
      return false;
    }
    connectedPlayer.getConnection().eventLoop().execute(() -> {
      if (connectedPlayer.getConnectedServer() != null
          || connectedPlayer.getConnectionInFlight() != null) {
        return;
      }
      if (result == null) {
        connectedPlayer.handleConnectionException(target, failure, true);
      } else if (!(result instanceof ConnectionRequestResults.Impl impl) || impl.isSafe()) {
        connectedPlayer.handleConnectionException(target, DisconnectPacket.create(
            result.getReasonComponent().orElse(Component.translatable(CONNECTION_LOST)),
            connectedPlayer.getProtocolVersion(), connectedPlayer.getConnection().getState()),
            true);
      }
    });
    return true;
  }

  private void arrive(QueueEntry entry) {
    openStore().arrive(entry.id(), entry.session());
    this.entries.remove(entry.id());
  }

  private void remove(QueueEntry entry, QueueMessage message, TagResolver tags) {
    openStore().leave(entry.id(), entry.session());
    this.entries.remove(entry.id());
    QueueSession session = this.sessions.get(entry.id());
    if (session != null) {
      send(session.player(), message, tags);
    }
  }

  private void sendPositions() {
    QueueConfiguration settings = configuration();
    long now = this.clock.getAsLong();
    for (QueueEntry entry : this.entries.values()) {
      QueueSession session = this.sessions.get(entry.id());
      // Messages to players who are switching servers would arrive late and all at once
      if (entry.sending() || session == null
          || session.player().getProtocolState() != ProtocolState.PLAY
          || currentServer(session.player()).isEmpty()) {
        continue;
      }
      TagResolver tags = describe(entry);
      if (settings.actionBar()) {
        render(QueueMessage.ACTION_BAR, tags)
            .ifPresent(message -> session.player().sendActionBar(message));
      }
      if (settings.messageInterval().isPositive()
          && now - session.lastMessage() >= settings.messageInterval().toMillis()) {
        session.setLastMessage(now);
        send(session.player(), QueueMessage.POSITION, tags);
      }
    }
  }

  private TagResolver describe(QueueEntry entry) {
    // A player who is being sent has no position anymore
    int position = Math.max(1, entry.position());
    TagResolver tags = TagResolver.resolver(
        Placeholder.component("queue", displayName(entry.queue())),
        Placeholder.unparsed("position", Integer.toString(position)),
        Placeholder.unparsed("size", Integer.toString(Math.max(position, entry.size()))),
        Placeholder.unparsed("eta", formatDuration(
            configuration().sendInterval().multipliedBy(position))));
    return TagResolver.resolver(tags, Placeholder.component("status",
        render(statusOf(entry.queue()), tags).orElse(Component.empty())));
  }

  private QueueMessage statusOf(String queue) {
    List<String> servers = serversOf(queue);
    if (!this.available) {
      return QueueMessage.STATUS_UNAVAILABLE;
    } else if (this.paused.contains(queue)) {
      return QueueMessage.STATUS_PAUSED;
    } else if (this.monitor.areOffline(servers)) {
      return QueueMessage.STATUS_OFFLINE;
    }
    List<ServerCapacity> online =
        this.monitor.findOnline(servers, configuration().maxPlayers());
    return !online.isEmpty()
        && online.stream().allMatch(server -> server.players() >= server.maxPlayers())
        ? QueueMessage.STATUS_FULL : QueueMessage.STATUS_WAITING;
  }

  static String formatDuration(Duration duration) {
    // Rounded up, so that there is always some time left
    long seconds = duration.plusMillis(999).toSeconds();
    if (seconds < 60) {
      return seconds + "s";
    } else if (seconds < 3600) {
      return seconds / 60 + "m " + seconds % 60 + "s";
    }
    return seconds / 3600 + "h " + seconds % 3600 / 60 + "m";
  }

  private Component displayName(String queue) {
    String name = configuration().displayNames().get(queue);
    return name != null ? MiniMessage.miniMessage().deserialize(name)
        : Component.text(findQueue(queue).map(ServerQueue::name).orElse(queue));
  }

  private TagResolver serverTag(RegisteredServer target) {
    String name = target.getServerInfo().getName();
    String displayName = configuration().displayNames().get(name.toLowerCase(Locale.ROOT));
    return Placeholder.component("server", displayName != null
        ? MiniMessage.miniMessage().deserialize(displayName) : Component.text(name));
  }

  private Optional<Component> render(QueueMessage message, TagResolver... tags) {
    String text = configuration().messages().getOrDefault(message.key(), "");
    return text.isEmpty() ? Optional.empty()
        : Optional.of(MiniMessage.miniMessage().deserialize(text, tags));
  }

  private void send(Player player, QueueMessage message, TagResolver... tags) {
    render(message, tags).ifPresent(player::sendMessage);
  }

  private List<String> serversOf(String queue) {
    return findQueue(queue).map(ServerQueue::servers).orElse(List.of());
  }

  private static Optional<String> currentServer(Player player) {
    return player.getCurrentServer()
        .map(connection -> connection.getServerInfo().getName().toLowerCase(Locale.ROOT));
  }

  private boolean isOnServerOf(Player player, String queue) {
    return currentServer(player).filter(serversOf(queue)::contains).isPresent();
  }

  /** Returns the entry of a player, but not if it belongs to an earlier connection. */
  private @Nullable QueueEntry entryOf(Player player) {
    QueueEntry entry = this.entries.get(player.getUniqueId());
    QueueSession session = this.sessions.get(player.getUniqueId());
    return entry != null && session != null && session.player() == player
        && session.id().equals(entry.session()) ? entry : null;
  }

  private QueueSession session(Player player) {
    return this.sessions.compute(player.getUniqueId(), (id, session) ->
        session != null && session.player() == player ? session : new QueueSession(player));
  }

  private static String plainText(@Nullable Component component) {
    return component == null ? ""
        : PLAIN_TEXT.serialize(component).toLowerCase(Locale.ROOT);
  }

  private static boolean containsAny(String text, List<String> parts) {
    return parts.stream().anyMatch(text::contains);
  }

  private QueueStore openStore() {
    if (!this.available) {
      throw new QueueStoreException("The queues are not available", null);
    }
    return openStoreForSync();
  }

  private QueueStore openStoreForSync() {
    if (this.store == null) {
      throw new QueueStoreException("The queues are turned off", null);
    }
    return this.store;
  }

  private <T> CompletableFuture<T> submit(Supplier<T> operation) {
    return CompletableFuture.supplyAsync(() -> {
      try {
        return operation.get();
      } catch (QueueStoreException e) {
        onStoreFailure(e);
        throw e;
      }
    }, this.worker);
  }

  private void run(Player player, Runnable operation) {
    run(() -> {
      try {
        operation.run();
      } catch (QueueStoreException e) {
        send(player, QueueMessage.UNAVAILABLE);
        throw e;
      }
    });
  }

  private void run(Runnable operation) {
    try {
      operation.run();
    } catch (QueueStoreException e) {
      onStoreFailure(e);
    } catch (RuntimeException e) {
      logger.error("An error occurred in the server queues", e);
    }
  }

  private void onStoreFailure(QueueStoreException failure) {
    if (this.store == null) {
      return;
    }
    if (this.available) {
      this.available = false;
      logger.error("The server queues are not available. Trying again every {} seconds.",
          RECONNECT_INTERVAL.toSeconds(), failure);
    }
    this.nextSync = Math.max(this.nextSync,
        this.clock.getAsLong() + RECONNECT_INTERVAL.toMillis());
  }
}
