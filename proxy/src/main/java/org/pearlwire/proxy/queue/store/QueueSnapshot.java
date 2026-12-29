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

import java.util.List;
import java.util.Set;

/**
 * The state of the queues from the view of one proxy.
 *
 * @param isLost whether the store has lost or reset data since the last snapshot
 * @param paused the queues that don't send players
 * @param entries the players of this proxy
 */
public record QueueSnapshot(boolean isLost, Set<String> paused, List<QueueEntry> entries) {
}
