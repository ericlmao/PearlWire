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
 * A player who joins a queue.
 *
 * @param id the ID of the player
 * @param name the name of the player
 * @param session identifies the connection of the player to a proxy. When a player reconnects, the
 *                old proxy can't change the entry of the new connection.
 * @param queue the queue
 * @param priority the priority, players with a higher one are sent first
 * @param ignoresFull whether the player is sent to full servers
 */
public record QueueMember(UUID id, String name, String session, String queue, int priority,
    boolean ignoresFull) {
}
