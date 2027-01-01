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

package org.pearlwire.proxy.connection.client;

import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.pearlwire.proxy.config.FloodLimitsConfiguration;

/**
 * Counts the packets of a player that wait for something, such as the event of a plugin. They stay
 * in memory until then, so the player is disconnected if there are too many.
 */
public final class PendingPackets {

  private static final Logger logger = LogManager.getLogger(PendingPackets.class);

  private final ConnectedPlayer player;
  private final String kind;
  private final IntSupplier maxCount;
  private final LongSupplier maxBytes;
  private final AtomicInteger count = new AtomicInteger();
  private final AtomicLong bytes = new AtomicLong();
  private final AtomicBoolean overflowed = new AtomicBoolean();

  private PendingPackets(ConnectedPlayer player, String kind, IntSupplier maxCount,
      LongSupplier maxBytes) {
    this.player = player;
    this.kind = kind;
    this.maxCount = maxCount;
    this.maxBytes = maxBytes;
  }

  /**
   * Creates a counter for the plugin messages that wait for a plugin.
   *
   * @param server the proxy
   * @param player the player who sends the messages
   * @return the counter
   */
  public static PendingPackets ofPluginMessages(VelocityServer server, ConnectedPlayer player) {
    return new PendingPackets(player, "plugin messages",
        () -> limits(server).pluginMessages(), () -> limits(server).pluginMessageSize() * 1024L);
  }

  /**
   * Creates a counter for the packets in a chat queue.
   *
   * @param server the proxy
   * @param player the player who sends the packets
   * @return the counter
   */
  public static PendingPackets ofChat(VelocityServer server, ConnectedPlayer player) {
    return new PendingPackets(player, "chat messages", () -> limits(server).chatPackets(),
        () -> Long.MAX_VALUE);
  }

  private static FloodLimitsConfiguration limits(VelocityServer server) {
    return server.getPearlWireConfiguration().floodLimits();
  }

  /**
   * Counts a packet. If the result is {@code true}, {@link #release} has to be called with the same
   * size once the packet is done.
   *
   * @param size the size of the packet in bytes
   * @return {@code false} if the packet has to be dropped because the player exceeded the limits.
   *     This also disconnects the player.
   */
  public boolean reserve(int size) {
    if (this.overflowed.get()) {
      return false;
    }
    int newCount = this.count.incrementAndGet();
    long newBytes = this.bytes.addAndGet(size);
    if (newCount <= this.maxCount.getAsInt() && newBytes <= this.maxBytes.getAsLong()) {
      return true;
    }

    release(size);
    if (this.overflowed.compareAndSet(false, true)) {
      logger.warn("Disconnecting {} because too many of their {} are waiting for plugins "
          + "({} packets, {} bytes)", this.player, this.kind, newCount, newBytes);
      this.player.disconnect(
          Component.text("You sent too many " + this.kind + ".", NamedTextColor.RED));
    }
    return false;
  }

  /**
   * Removes a packet from the count.
   *
   * @param size the size of the packet in bytes
   */
  public void release(int size) {
    this.count.decrementAndGet();
    this.bytes.addAndGet(-size);
  }
}
