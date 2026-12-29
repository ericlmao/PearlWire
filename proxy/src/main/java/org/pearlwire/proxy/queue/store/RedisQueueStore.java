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

package org.pearlwire.proxy.queue.store;

import com.google.common.io.Resources;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.proxy.config.QueueConfiguration;
import org.pearlwire.proxy.server.ServerCapacity;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.exceptions.JedisNoScriptException;

/**
 * Shares the queues with other proxies through Redis. Every operation is a call of
 * {@code queue.lua}, which Redis runs atomically.
 */
public final class RedisQueueStore implements QueueStore {

  private static final int TIMEOUT_MILLIS = 2000;
  private static final String SCRIPT = loadScript();

  private final RedisClient client;
  private final List<String> keys;
  private final String proxy = UUID.randomUUID().toString();
  private @Nullable String scriptHash;
  // What the last sync returned. This shows if Redis has lost data since.
  private @Nullable String epoch;
  private long revision;
  private long lastSequence;

  /**
   * Creates a store. This doesn't connect to Redis yet.
   *
   * @param settings the settings of the connection
   */
  public RedisQueueStore(QueueConfiguration.Redis settings) {
    ConnectionPoolConfig pool = new ConnectionPoolConfig();
    pool.setMaxTotal(2);
    pool.setMaxWait(Duration.ofMillis(TIMEOUT_MILLIS));
    pool.setJmxEnabled(false);
    // Otherwise the first operation after a restart of Redis fails
    pool.setTestOnBorrow(true);

    this.client = RedisClient.builder()
        .hostAndPort(new HostAndPort(settings.host(), settings.port()))
        .clientConfig(DefaultJedisClientConfig.builder()
            .connectionTimeoutMillis(TIMEOUT_MILLIS)
            .socketTimeoutMillis(TIMEOUT_MILLIS)
            .user(settings.username().isEmpty() ? null : settings.username())
            .password(settings.password().isEmpty() ? null : settings.password())
            .database(settings.database())
            .ssl(settings.tls())
            .build())
        .poolConfig(pool)
        .build();
    // The braces keep all keys on the same node of a cluster
    this.keys = List.of("pearlwire:{" + settings.network() + "}:queue:");
  }

  private static String loadScript() {
    try {
      return Resources.toString(Resources.getResource(RedisQueueStore.class, "queue.lua"),
          StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Override
  public QueueEntry join(QueueMember member, OptionalLong sequence) {
    return toEntry(run("join", member.id(), member.name(), member.session(), member.queue(),
        member.priority(), member.ignoresFull(),
        sequence.isPresent() ? sequence.getAsLong() : "", this.lastSequence));
  }

  @Override
  public Optional<String> resume(UUID player, String session, boolean takeover) {
    return Optional.ofNullable((String) run("resume", player, session, takeover));
  }

  @Override
  public void leave(UUID player, String session) {
    run("leave", player, session);
  }

  @Override
  public void disconnect(UUID player, String session, Duration grace) {
    run("disconnect", player, session, grace.toMillis());
  }

  @Override
  public Optional<Dispatch> dispatch(String queue, List<ServerCapacity> servers, Duration interval,
      Duration timeout) {
    List<Object> arguments = new ArrayList<>(
        List.of(queue, interval.toMillis(), timeout.toMillis()));
    for (ServerCapacity server : servers) {
      arguments.addAll(
          List.of(server.name(), server.players(), server.maxPlayers(), server.age()));
    }
    List<?> result = (List<?>) run("dispatch", arguments.toArray());
    return result == null ? Optional.empty() : Optional.of(
        new Dispatch(UUID.fromString((String) result.get(0)), (String) result.get(1)));
  }

  @Override
  public void arrive(UUID player, String session) {
    run("arrive", player, session);
  }

  @Override
  public OptionalInt fail(UUID player, String session, Duration delay, boolean counts) {
    int attempts = toInt(run("fail", player, session, delay.toMillis(), counts));
    return attempts < 0 ? OptionalInt.empty() : OptionalInt.of(attempts);
  }

  @Override
  public QueueSnapshot sync(Duration grace) {
    List<?> result = (List<?>) run("sync", grace.toMillis(), UUID.randomUUID());
    String newEpoch = (String) result.get(0);
    long newRevision = (Long) result.get(1);
    final boolean isLost = this.epoch != null
        && (!this.epoch.equals(newEpoch) || newRevision <= this.revision);
    this.epoch = newEpoch;
    this.revision = newRevision;
    this.lastSequence = Math.max(this.lastSequence, (Long) result.get(2));

    Set<String> paused = Set.copyOf(toStrings(result.get(3)));
    List<QueueEntry> entries = ((List<?>) result.get(4)).stream()
        .map(RedisQueueStore::toEntry)
        .toList();
    return new QueueSnapshot(isLost, paused, entries);
  }

  @Override
  public void setPaused(String queue, boolean paused) {
    run("pause", queue, paused);
  }

  @Override
  public QueueListing list(String queue, int limit) {
    List<?> result = (List<?>) run("list", queue, limit);
    return new QueueListing(toInt(result.get(0)), toStrings(result.get(1)));
  }

  @Override
  public Optional<String> kick(String name) {
    return Optional.ofNullable((String) run("kick", name));
  }

  @Override
  public void shutdown(Duration grace) {
    try {
      run("shutdown", grace.toMillis());
    } finally {
      close();
    }
  }

  @Override
  public void close() {
    this.client.close();
  }

  private @Nullable Object run(String operation, Object... arguments) {
    List<String> values = new ArrayList<>(arguments.length + 2);
    values.add(operation);
    values.add(this.proxy);
    for (Object argument : arguments) {
      values.add(argument.toString());
    }

    try {
      if (this.scriptHash == null) {
        this.scriptHash = this.client.scriptLoad(SCRIPT);
      }
      try {
        return this.client.evalsha(this.scriptHash, this.keys, values);
      } catch (JedisNoScriptException e) {
        // Redis has restarted. The script did not run, so it is safe to run it now.
        return this.client.eval(SCRIPT, this.keys, values);
      }
    } catch (JedisException e) {
      throw new QueueStoreException("Unable to run " + operation + " on Redis", e);
    }
  }

  private static QueueEntry toEntry(@Nullable Object result) {
    List<?> values = (List<?>) result;
    return new QueueEntry(UUID.fromString((String) values.get(0)), (String) values.get(1),
        (String) values.get(2), "sending".equals(values.get(3)), toInt(values.get(4)),
        toInt(values.get(5)), (Long) values.get(6));
  }

  private static int toInt(@Nullable Object value) {
    return Math.toIntExact((Long) value);
  }

  private static List<String> toStrings(Object values) {
    return ((List<?>) values).stream().map(String.class::cast).toList();
  }
}
