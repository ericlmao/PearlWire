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

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;
import org.pearlwire.proxy.server.ServerCapacity;

/**
 * Keeps the queues. A player is in one queue at most, and has one of these states:
 *
 * <ul>
 *   <li>waiting: the player has a position
 *   <li>sending: the player's proxy is connecting them to a server, which has a slot reserved
 *   <li>away: the player has disconnected and can return to their place for a while
 * </ul>
 *
 * <p>All methods may block and throw a {@link QueueStoreException}. They are not called by more than
 * one thread at a time.
 */
public interface QueueStore extends AutoCloseable {

  /**
   * Adds a player to a queue and removes them from the one they were in. If it is the same queue,
   * they keep their place among players with the same priority.
   *
   * @param member the player
   * @param sequence the sequence of an entry to restore, or empty for a new one
   * @return the entry
   */
  QueueEntry join(QueueMember member, OptionalLong sequence);

  /**
   * Makes a player wait again who was away or belonged to another proxy.
   *
   * @param player the ID of the player
   * @param session the session of the player
   * @param takeover whether to do this if the entry has another session
   * @return the queue, or empty if there is no entry
   */
  Optional<String> resume(UUID player, String session, boolean takeover);

  /**
   * Removes a player from their queue. Does nothing if the entry has another session.
   *
   * @param player the ID of the player
   * @param session the session of the player
   */
  void leave(UUID player, String session);

  /**
   * Marks a player as away. Does nothing if the entry has another session.
   *
   * @param player the ID of the player
   * @param session the session of the player
   * @param grace how long the player can return
   */
  void disconnect(UUID player, String session, Duration grace);

  /**
   * Finds the next player to send, and reserves a slot on the server with the fewest players.
   *
   * @param queue the queue
   * @param servers the servers of the queue that are online
   * @param interval the time between two players
   * @param timeout how long to reserve the slot. The player waits again after that.
   * @return the player, or empty if no player of this proxy can be sent now
   */
  Optional<Dispatch> dispatch(String queue, List<ServerCapacity> servers, Duration interval,
      Duration timeout);

  /**
   * Removes a player who has reached the server from their queue. They still take a slot until the
   * players on the server are counted again. Does nothing if the entry has another session.
   *
   * @param player the ID of the player
   * @param session the session of the player
   */
  void arrive(UUID player, String session);

  /**
   * Makes a player wait again who could not be sent. Does nothing if the entry has another session.
   * If this was not an attempt to connect, a longer delay from an earlier one stays.
   *
   * @param player the ID of the player
   * @param session the session of the player
   * @param delay the time before the next attempt
   * @param counts whether this was an attempt to connect
   * @return the attempts so far, or empty if there is no entry
   */
  OptionalInt fail(UUID player, String session, Duration delay, boolean counts);

  /**
   * Tells the store that this proxy is running, and handles everything that has timed out. The
   * players of proxies that have stopped are away.
   *
   * @param grace how long the players of stopped proxies can return
   * @return the state of the queues
   */
  QueueSnapshot sync(Duration grace);

  /**
   * Pauses or resumes a queue on all proxies.
   *
   * @param queue the queue
   * @param paused whether the queue is paused
   */
  void setPaused(String queue, boolean paused);

  /**
   * Lists the players waiting in a queue.
   *
   * @param queue the queue
   * @param limit the most names to return
   * @return the players
   */
  QueueListing list(String queue, int limit);

  /**
   * Removes a player of any proxy from their queue.
   *
   * @param name the name of the player, in any case
   * @return the queue, or empty if there is no entry
   */
  Optional<String> kick(String name);

  /**
   * Marks all players of this proxy as away and closes the store.
   *
   * @param grace how long the players can return
   */
  void shutdown(Duration grace);

  /** Closes the store without changing the queues. */
  @Override
  void close();
}
