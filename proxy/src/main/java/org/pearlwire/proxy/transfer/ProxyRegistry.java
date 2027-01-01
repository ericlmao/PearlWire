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

import java.util.List;

/**
 * Knows which proxies of the network are running and accept transferred players. The methods can
 * block and throw a {@link RuntimeException} if the registry is not available.
 */
interface ProxyRegistry extends AutoCloseable {

  /**
   * Tells the other proxies that this one accepts players. They forget it after a few seconds unless
   * this is repeated.
   *
   * @param proxy this proxy
   */
  void announce(ProxyInfo proxy);

  /** Tells the other proxies to send no more players to this one. */
  void withdraw();

  /**
   * Finds the other proxies that accept players.
   *
   * @return the proxies
   */
  List<ProxyInfo> findOthers();

  @Override
  void close();
}
