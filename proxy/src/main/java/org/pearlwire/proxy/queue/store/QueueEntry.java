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

import java.util.UUID;

/**
 * The place of a player in a queue.
 *
 * @param id the ID of the player
 * @param session the session that the player joined with
 * @param queue the queue
 * @param sending whether the player is being sent to a server. They have no position then.
 * @param position the position, starting at 1
 * @param size how many players are waiting in the queue
 * @param sequence orders the players with the same priority
 */
public record QueueEntry(UUID id, String session, String queue, boolean sending, int position,
    int size, long sequence) {
}
