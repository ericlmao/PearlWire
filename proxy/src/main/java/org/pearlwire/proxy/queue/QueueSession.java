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

import com.velocitypowered.api.proxy.Player;
import java.util.UUID;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * The connection of a player to this proxy.
 */
final class QueueSession {

  private final Player player;
  private final String id = UUID.randomUUID().toString();
  // The queue to join on the next server
  private volatile @Nullable String requeue;
  // The queue the player should have joined automatically
  private @Nullable String missedQueue;
  private volatile boolean kicked;
  private boolean connecting;
  private long busyUntil;
  private boolean resumed;
  private long lastMessage;

  QueueSession(Player player) {
    this.player = player;
  }

  Player player() {
    return this.player;
  }

  String id() {
    return this.id;
  }

  void setRequeue(String queue) {
    this.requeue = queue;
  }

  @Nullable String takeRequeue() {
    String queue = this.requeue;
    this.requeue = null;
    return queue;
  }

  /**
   * Returns whether a server has kicked the player since the queue started to connect them.
   *
   * @return whether a server has kicked the player
   */
  boolean isKicked() {
    return this.kicked;
  }

  void setKicked(boolean kicked) {
    this.kicked = kicked;
  }

  /**
   * Returns whether the queue is connecting the player to a server.
   *
   * @return whether the player is connecting
   */
  boolean isConnecting() {
    return this.connecting;
  }

  void setConnecting(boolean connecting) {
    this.connecting = connecting;
  }

  /**
   * Returns until when the store passes over the player.
   *
   * @return the time
   */
  long busyUntil() {
    return this.busyUntil;
  }

  void setBusyUntil(long time) {
    this.busyUntil = time;
  }

  @Nullable String missedQueue() {
    return this.missedQueue;
  }

  void setMissedQueue(@Nullable String queue) {
    this.missedQueue = queue;
  }

  /**
   * Returns whether the proxy has checked if the player was in a queue before they connected.
   *
   * @return whether the proxy has checked it
   */
  boolean isResumed() {
    return this.resumed;
  }

  void setResumed() {
    this.resumed = true;
  }

  long lastMessage() {
    return this.lastMessage;
  }

  void setLastMessage(long time) {
    this.lastMessage = time;
  }
}
