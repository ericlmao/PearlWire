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

package org.pearlwire.proxy.redis;

import java.time.Duration;
import org.pearlwire.proxy.config.QueueConfiguration;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.RedisClient;

/**
 * Connects to the Redis server that the proxies of a network share.
 */
public final class RedisClients {

  private static final int TIMEOUT_MILLIS = 2000;

  private RedisClients() {
  }

  /**
   * Creates a client. This doesn't connect to Redis yet.
   *
   * @param settings the settings of the connection
   * @return the client
   */
  public static RedisClient create(QueueConfiguration.Redis settings) {
    ConnectionPoolConfig pool = new ConnectionPoolConfig();
    pool.setMaxTotal(2);
    pool.setMaxWait(Duration.ofMillis(TIMEOUT_MILLIS));
    pool.setJmxEnabled(false);
    // Otherwise the first operation after a restart of Redis fails
    pool.setTestOnBorrow(true);

    return RedisClient.builder()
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
  }

  /**
   * Returns what the keys of a network start with.
   *
   * @param settings the settings of the connection
   * @return the start of the keys
   */
  public static String keyPrefix(QueueConfiguration.Redis settings) {
    // The braces keep all keys on the same node of a cluster
    return "pearlwire:{" + settings.network() + "}:";
  }
}
