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

package org.pearlwire.proxy.command.builtin;

import com.mojang.brigadier.Command;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.proxy.Player;
import org.pearlwire.proxy.queue.QueueManager;

/**
 * Implements the {@code /leavequeue} command.
 */
public final class LeaveQueueCommand {

  private LeaveQueueCommand() {
  }

  /**
   * Creates the command.
   *
   * @param queues the queues
   * @return the command
   */
  public static BrigadierCommand create(QueueManager queues) {
    // Has no permission, because players can also get into a queue without a command
    return new BrigadierCommand(BrigadierCommand.literalArgumentBuilder("leavequeue")
        .requires(source -> source instanceof Player)
        .executes(context -> {
          queues.leave((Player) context.getSource());
          return Command.SINGLE_SUCCESS;
        }));
  }
}
