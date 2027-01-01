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

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.velocitypowered.proxy.util.AddressUtil;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.pearlwire.proxy.config.QueueConfiguration;
import redis.clients.jedis.RedisClient;

/**
 * Runs with the Redis server on {@code localhost} whose port is in {@code PEARLWIRE_TEST_REDIS_PORT}.
 */
@EnabledIfEnvironmentVariable(named = "PEARLWIRE_TEST_REDIS_PORT", matches = "\\d+")
class RedisProxyRegistryTest {

  private static final Duration LONG = Duration.ofMinutes(1);

  private final String network = "test-" + UUID.randomUUID();
  private final RedisClient client = RedisClient.create("127.0.0.1", port());
  private final ProxyRegistry registry = create(LONG);

  private static int port() {
    return Integer.parseInt(System.getenv("PEARLWIRE_TEST_REDIS_PORT"));
  }

  private ProxyRegistry create(Duration expiry) {
    return new RedisProxyRegistry(new QueueConfiguration.Redis(true, "127.0.0.1", port(), "", "",
        0, false, this.network), expiry);
  }

  private static ProxyInfo proxy(String address, int players) {
    return new ProxyInfo(AddressUtil.parseAddress(address), players);
  }

  @AfterEach
  void disconnect() {
    Set<String> keys = this.client.keys("pearlwire:{" + this.network + "}:*");
    if (!keys.isEmpty()) {
      this.client.del(keys.toArray(String[]::new));
    }
    this.client.close();
    this.registry.close();
  }

  @Test
  void findsOtherProxiesWithLatestPlayerCount() {
    try (ProxyRegistry other = create(LONG); ProxyRegistry third = create(LONG)) {
      assertEquals(List.of(), this.registry.findOthers());

      this.registry.announce(proxy("one.example.com:25565", 1));
      other.announce(proxy("two.example.com:25566", 2));
      other.announce(proxy("two.example.com:25566", 3));
      assertEquals(List.of(proxy("two.example.com:25566", 3)), this.registry.findOthers());
      assertEquals(List.of(proxy("one.example.com:25565", 1)), other.findOthers());

      third.announce(proxy("[2001:db8::1]:25567", 4));
      assertEquals(
          Set.of(proxy("two.example.com:25566", 3), proxy("[2001:db8::1]:25567", 4)),
          Set.copyOf(this.registry.findOthers()));
    }
  }

  @Test
  void forgetsProxiesThatStop() {
    try (ProxyRegistry other = create(LONG)) {
      other.announce(proxy("two.example.com", 2));
      assertEquals(1, this.registry.findOthers().size());

      other.withdraw();
      assertEquals(List.of(), this.registry.findOthers());
      assertEquals(Set.of(), this.client.keys("pearlwire:{" + this.network + "}:*"));
    }
  }

  @Test
  void forgetsProxiesThatCrash() throws InterruptedException {
    try (ProxyRegistry other = create(Duration.ofMillis(50))) {
      other.announce(proxy("two.example.com", 2));
      Thread.sleep(80);
      assertEquals(List.of(), this.registry.findOthers());
      assertEquals(Set.of(), this.client.keys("pearlwire:{" + this.network + "}:*"));

      other.announce(proxy("two.example.com", 2));
      assertEquals(1, this.registry.findOthers().size());
    }
  }
}
