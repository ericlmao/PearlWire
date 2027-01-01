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

import com.google.common.net.HostAndPort;
import com.velocitypowered.proxy.util.AddressUtil;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.pearlwire.proxy.config.QueueConfiguration;
import org.pearlwire.proxy.redis.RedisClients;
import redis.clients.jedis.RedisClient;

/**
 * Shares the running proxies through Redis. Each proxy has a key that expires if the proxy stops
 * renewing it, and a set has the IDs of all proxies.
 */
final class RedisProxyRegistry implements ProxyRegistry {

  private final RedisClient client;
  private final Duration expiry;
  private final String prefix;
  private final String proxies;
  private final String id = UUID.randomUUID().toString();

  /**
   * Creates a registry. This doesn't connect to Redis yet.
   *
   * @param settings the settings of the connection
   * @param expiry when other proxies forget this one
   */
  RedisProxyRegistry(QueueConfiguration.Redis settings, Duration expiry) {
    this.client = RedisClients.create(settings);
    this.expiry = expiry;
    this.prefix = RedisClients.keyPrefix(settings) + "proxy:";
    this.proxies = RedisClients.keyPrefix(settings) + "proxies";
  }

  @Override
  public void announce(ProxyInfo proxy) {
    HostAndPort address =
        HostAndPort.fromParts(proxy.address().getHostString(), proxy.address().getPort());
    this.client.psetex(this.prefix + this.id, this.expiry.toMillis(),
        proxy.players() + " " + address);
    this.client.sadd(this.proxies, this.id);
  }

  @Override
  public void withdraw() {
    this.client.del(this.prefix + this.id);
    this.client.srem(this.proxies, this.id);
  }

  @Override
  public List<ProxyInfo> findOthers() {
    List<String> ids = this.client.smembers(this.proxies).stream()
        .filter(other -> !other.equals(this.id))
        .toList();
    if (ids.isEmpty()) {
      return List.of();
    }

    List<String> values =
        this.client.mget(ids.stream().map(other -> this.prefix + other).toArray(String[]::new));
    List<ProxyInfo> others = new ArrayList<>();
    for (int i = 0; i < ids.size(); i++) {
      String value = values.get(i);
      if (value == null) {
        // The proxy has crashed. If it is only slow, it adds itself again.
        this.client.srem(this.proxies, ids.get(i));
      } else {
        String[] parts = value.split(" ", 2);
        others.add(new ProxyInfo(AddressUtil.parseAddress(parts[1]), Integer.parseInt(parts[0])));
      }
    }
    return others;
  }

  @Override
  public void close() {
    this.client.close();
  }
}
