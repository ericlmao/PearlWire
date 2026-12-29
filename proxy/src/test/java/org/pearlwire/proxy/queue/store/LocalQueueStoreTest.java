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

class LocalQueueStoreTest extends QueueStoreContract {

  private long now = 1000;
  private final LocalQueueStore store = new LocalQueueStore(() -> this.now);

  @Override
  QueueStore store() {
    return this.store;
  }

  @Override
  void advance(Duration duration) {
    this.now += duration.toMillis();
  }
}
