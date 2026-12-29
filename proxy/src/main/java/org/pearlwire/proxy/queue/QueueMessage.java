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

import java.util.Locale;

/**
 * The messages in {@code queue.messages}.
 */
enum QueueMessage {
  JOINED,
  RESUMED,
  POSITION,
  ACTION_BAR,
  SENDING,
  LEFT,
  REMOVED,
  FAILED,
  GAVE_UP,
  REJECTED,
  ALREADY_QUEUED,
  ALREADY_CONNECTED,
  NOT_QUEUED,
  UNKNOWN_QUEUE,
  NO_PERMISSION,
  UNAVAILABLE,
  STATUS_WAITING,
  STATUS_PAUSED,
  STATUS_FULL,
  STATUS_OFFLINE,
  STATUS_UNAVAILABLE;

  /**
   * Returns the name of the setting.
   *
   * @return the name
   */
  String key() {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }
}
