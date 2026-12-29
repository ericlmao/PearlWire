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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.pearlwire.proxy.config.QueueConfiguration;
import org.pearlwire.proxy.server.ServerCapacity;
import redis.clients.jedis.RedisClient;

/**
 * Runs with the Redis server on {@code localhost} whose port is in {@code PEARLWIRE_TEST_REDIS_PORT}.
 */
@EnabledIfEnvironmentVariable(named = "PEARLWIRE_TEST_REDIS_PORT", matches = "\\d+")
class RedisQueueStoreTest extends QueueStoreContract {

  private final String network = "test-" + UUID.randomUUID();
  private final String prefix = "pearlwire:{" + this.network + "}:queue:";
  private RedisClient client;
  private RedisQueueStore store;
  private RedisQueueStore other;

  @BeforeEach
  void connect() {
    this.client = RedisClient.create("127.0.0.1", port());
    this.store = create();
    this.other = create();
    this.store.sync(LONG);
    this.other.sync(LONG);
  }

  @AfterEach
  void disconnect() {
    Set<String> keys = this.client.keys("pearlwire:{" + this.network + "}:*");
    if (!keys.isEmpty()) {
      this.client.del(keys.toArray(String[]::new));
    }
    this.store.close();
    this.other.close();
    this.client.close();
  }

  private static int port() {
    return Integer.parseInt(System.getenv("PEARLWIRE_TEST_REDIS_PORT"));
  }

  private RedisQueueStore create() {
    return new RedisQueueStore(new QueueConfiguration.Redis(true, "127.0.0.1", port(), "", "", 0,
        false, this.network));
  }

  @Override
  QueueStore store() {
    return this.store;
  }

  @Override
  void advance(Duration duration) throws InterruptedException {
    Thread.sleep(duration.plusMillis(20));
  }

  @Test
  void sharesOrderAndInterval() throws InterruptedException {
    join(this.alice, 0);
    this.other.join(member(this.bob, 0), OptionalLong.empty());
    join(this.carol, 0);

    assertEquals(2, this.other.sync(LONG).entries().getFirst().position());
    assertEquals(3, entry(this.carol).position());
    assertEquals(Optional.empty(), this.other.dispatch("game", ONLINE, SHORT, LONG));
    assertEquals(Optional.of(this.alice), dispatch(SHORT));
    assertEquals(Optional.empty(), this.other.dispatch("game", ONLINE, SHORT, LONG));
    advance(SHORT);
    assertEquals(Optional.empty(), dispatch(SHORT));
    assertEquals(Optional.of(new Dispatch(this.bob, "game")),
        this.other.dispatch("game", ONLINE, SHORT, LONG));
  }

  @Test
  void sendsEveryPlayerOnceAcrossProxies() {
    int players = 200;
    for (int i = 0; i < players; i++) {
      (i % 3 == 0 ? this.store : this.other)
          .join(member(UUID.randomUUID(), i % 5), OptionalLong.empty());
    }
    Set<UUID> sent = ConcurrentHashMap.newKeySet();
    List<UUID> all = new ArrayList<>();
    List<CompletableFuture<Void>> proxies = List.of(this.store, this.other).stream()
        .map(proxy -> CompletableFuture.runAsync(() -> {
          long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
          while (sent.size() < players && System.nanoTime() < end) {
            proxy.dispatch("game", ONLINE_UNLIMITED, NONE, LONG).ifPresent(next -> {
              sent.add(next.player());
              synchronized (all) {
                all.add(next.player());
              }
            });
          }
        })).toList();
    proxies.forEach(CompletableFuture::join);

    assertEquals(players, all.size());
    assertEquals(players, new HashSet<>(all).size());
  }

  private static final List<ServerCapacity> ONLINE_UNLIMITED =
      List.of(new ServerCapacity("game", 0, Integer.MAX_VALUE, 0));

  @Test
  void movesPlayerBetweenProxies() {
    join(this.alice, 0);
    this.other.join(member(this.bob, 0), OptionalLong.empty());

    // The player joins the other proxy before the first one notices that they left
    assertEquals(Optional.of("game"), this.other.resume(this.alice, "new", true));
    this.store.disconnect(this.alice, "session", NONE);

    assertEquals(List.of(), this.store.sync(LONG).entries());
    assertEquals(2, this.other.sync(LONG).entries().size());
    assertEquals(Optional.of(new Dispatch(this.alice, "game")),
        this.other.dispatch("game", ONLINE, NONE, LONG));
  }

  @Test
  void keepsPlayersOfStoppedProxy() {
    join(this.alice, 0);
    this.other.join(member(this.bob, 0), OptionalLong.empty());
    this.client.zrange(this.prefix + "proxies", 0, -1)
        .forEach(proxy -> this.client.zadd(this.prefix + "proxies", 1, proxy));

    this.other.sync(NONE);
    assertEquals(1, this.other.sync(NONE).entries().getFirst().position());
    // The proxy was only slow and still has the player
    assertEquals(List.of(), this.store.sync(NONE).entries());
    assertEquals(Optional.of("game"), this.store.resume(this.alice, "session", false));
    assertEquals(1, entry(this.alice).position());
  }

  @Test
  void keepsPlayersAfterShutdown() {
    join(this.alice, 0);
    this.store.shutdown(LONG);

    assertEquals(1, this.client.zcard(this.prefix + "proxies"));
    assertEquals(Optional.of("game"), this.other.resume(this.alice, "new", true));
  }

  @Test
  void passesOverPlayersThatTheirProxyDoesNotSend() throws InterruptedException {
    List<RedisQueueStore> proxies = new ArrayList<>(List.of(this.other));
    for (int i = 0; i < 6; i++) {
      proxies.add(create());
    }
    for (RedisQueueStore proxy : proxies) {
      proxy.sync(LONG);
      for (int i = 0; i < 20; i++) {
        proxy.join(member(UUID.randomUUID(), 0), OptionalLong.empty());
      }
    }
    join(this.alice, 0);
    join(this.bob, 0);

    long start = System.nanoTime();
    Optional<UUID> sent = Optional.empty();
    while (sent.isEmpty() && System.nanoTime() - start < Duration.ofSeconds(10).toNanos()) {
      sent = dispatch(NONE);
      Thread.sleep(100);
    }
    assertEquals(Optional.of(this.alice), sent);
    Duration passed = Duration.ofNanos(System.nanoTime() - start);
    assertTrue(passed.toMillis() > 3000 && passed.toMillis() < 6000, passed.toString());

    // The other proxy can send its players again
    assertTrue(this.other.dispatch("game", ONLINE, NONE, LONG).isPresent());
    assertEquals(Optional.empty(), dispatch(NONE));
    proxies.stream().skip(1).forEach(RedisQueueStore::close);
  }

  @Test
  void keepsOrderOfProxiesThatWaitForTheirTurn() throws InterruptedException {
    List<ServerCapacity> full = List.of(new ServerCapacity("game", 100, 100, 0));
    for (int i = 0; i < 10; i++) {
      this.other.join(new QueueMember(UUID.randomUUID(), "Player", "session", "game", 0, true),
          OptionalLong.empty());
    }
    this.store.join(new QueueMember(this.alice, "Alice", "session", "game", 0, true),
        OptionalLong.empty());

    for (int i = 0; i < 9; i++) {
      assertEquals(Optional.empty(), this.store.dispatch("game", full, NONE, LONG));
      assertTrue(this.other.dispatch("game", full, NONE, LONG).isPresent());
      Thread.sleep(500);
    }
    assertEquals(Optional.empty(), this.store.dispatch("game", full, NONE, LONG));
  }

  @Test
  void noticesLostData() {
    assertFalse(this.store.sync(LONG).isLost());
    this.client.del(this.prefix + "epoch");
    assertTrue(this.store.sync(LONG).isLost());
    assertFalse(this.store.sync(LONG).isLost());

    // Redis was restored from a backup
    this.client.keys(this.prefix + "revision:*").forEach(key -> this.client.set(key, "0"));
    assertTrue(this.store.sync(LONG).isLost());
    assertFalse(this.store.sync(LONG).isLost());
  }

  @Test
  void addsNewPlayersBehindLostOnes() {
    join(this.alice, 0);
    final long sequence = join(this.bob, 0).sequence();
    this.store.sync(LONG);
    this.client.del(this.client.keys(this.prefix + "*")
        .toArray(String[]::new));

    join(this.carol, 0);
    this.store.join(member(this.bob, 0), OptionalLong.of(sequence));
    assertEquals(1, entry(this.bob).position());
    assertEquals(2, entry(this.carol).position());
  }

  @Test
  void runsAfterScriptsAreLost() {
    join(this.alice, 0);
    this.client.scriptFlush();
    assertEquals(1, entry(this.alice).position());
  }

  @Test
  void reportsUnavailableServer() {
    try (RedisQueueStore unavailable = new RedisQueueStore(new QueueConfiguration.Redis(true,
        "127.0.0.1", 1, "", "", 0, false, this.network))) {
      assertThrows(QueueStoreException.class, () -> unavailable.sync(LONG));
    }
  }
}
