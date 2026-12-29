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

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.permission.PermissionSubject;
import com.velocitypowered.api.permission.Tristate;
import org.pearlwire.proxy.config.QueueConfiguration;

/**
 * The permissions of the queues.
 */
public final class QueuePermissions {

  private static final String USE = "pearlwire.command.queue";
  private static final String ADMIN = "pearlwire.command.queueadmin";
  private static final String JOIN = "pearlwire.queue.join.";
  private static final String PRIORITY = "pearlwire.queue.priority.";
  private static final String FULL = "pearlwire.queue.full";

  private QueuePermissions() {
  }

  /**
   * Checks if someone may use the queues. This is allowed unless it is denied, like
   * {@code /server}.
   *
   * @param source who to check
   * @return whether they may use the queues
   */
  public static boolean canUse(CommandSource source) {
    return source.getPermissionValue(USE) != Tristate.FALSE;
  }

  /**
   * Checks if someone may manage the queues.
   *
   * @param source who to check
   * @return whether they may manage the queues
   */
  public static boolean canManage(CommandSource source) {
    return source.hasPermission(ADMIN);
  }

  /**
   * Checks if someone may join a queue.
   *
   * @param subject who to check
   * @param queue the ID of the queue
   * @param configuration the configuration
   * @return whether they may join the queue
   */
  public static boolean canJoin(PermissionSubject subject, String queue,
      QueueConfiguration configuration) {
    Tristate value = subject.getPermissionValue(JOIN + queue);
    return configuration.requirePermission() ? value == Tristate.TRUE : value != Tristate.FALSE;
  }

  /**
   * Finds the priority of a player.
   *
   * @param subject the player
   * @param queue the ID of the queue
   * @param maxPriority the highest priority to check
   * @return the priority
   */
  public static int priority(PermissionSubject subject, String queue, int maxPriority) {
    for (int priority = maxPriority; priority > 0; priority--) {
      if (subject.hasPermission(PRIORITY + priority)
          || subject.hasPermission(PRIORITY + queue + "." + priority)) {
        return priority;
      }
    }
    return 0;
  }

  /**
   * Checks if a player is sent to full servers.
   *
   * @param subject the player
   * @param queue the ID of the queue
   * @return whether the player is sent to full servers
   */
  public static boolean ignoresFull(PermissionSubject subject, String queue) {
    return subject.hasPermission(FULL) || subject.hasPermission(FULL + "." + queue);
  }
}
