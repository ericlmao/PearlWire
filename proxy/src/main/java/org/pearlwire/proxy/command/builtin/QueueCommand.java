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
import com.mojang.brigadier.arguments.StringArgumentType;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.proxy.command.builtin.ServerCommand;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.pearlwire.proxy.queue.QueueManager;
import org.pearlwire.proxy.queue.QueuePermissions;
import org.pearlwire.proxy.queue.ServerQueue;

/**
 * Implements the {@code /queue} command and the commands for a single queue.
 */
public final class QueueCommand {

  private static final String QUEUE_ARG = "queue";

  private QueueCommand() {
  }

  /**
   * Creates the {@code /queue} command.
   *
   * @param queues the queues
   * @return the command
   */
  public static BrigadierCommand create(QueueManager queues) {
    return new BrigadierCommand(BrigadierCommand.literalArgumentBuilder("queue")
        .requires(QueueCommand::isAllowed)
        .executes(context -> {
          Player player = (Player) context.getSource();
          queues.sendPosition(player).thenAccept(isQueued -> {
            if (!isQueued) {
              listQueues(player, queues);
            }
          });
          return Command.SINGLE_SUCCESS;
        })
        .then(BrigadierCommand.requiredArgumentBuilder(QUEUE_ARG, StringArgumentType.word())
            .suggests((context, builder) -> {
              for (ServerQueue queue : queues.joinableQueues(context.getSource())) {
                if (queue.id().startsWith(builder.getRemainingLowerCase())) {
                  builder.suggest(queue.name());
                }
              }
              return builder.buildFuture();
            })
            .executes(context -> {
              queues.join((Player) context.getSource(),
                  StringArgumentType.getString(context, QUEUE_ARG));
              return Command.SINGLE_SUCCESS;
            })));
  }

  /**
   * Creates a command that joins one queue. Players who may not join the queue don't have it.
   *
   * @param queues the queues
   * @param name the name of the command
   * @param queue the ID of the queue
   * @return the command
   */
  public static BrigadierCommand createShortcut(QueueManager queues, String name, String queue) {
    return new BrigadierCommand(BrigadierCommand.literalArgumentBuilder(name)
        .requires(source -> isAllowed(source) && queues.canJoin(source, queue))
        .executes(context -> {
          queues.join((Player) context.getSource(), queue);
          return Command.SINGLE_SUCCESS;
        }));
  }

  private static boolean isAllowed(CommandSource source) {
    return source instanceof Player && QueuePermissions.canUse(source);
  }

  private static void listQueues(Player player, QueueManager queues) {
    List<ServerQueue> joinable = queues.joinableQueues(player);
    if (joinable.isEmpty()) {
      player.sendMessage(Component.text("There are no queues you can join.", NamedTextColor.RED));
      return;
    }
    if (joinable.size() > ServerCommand.MAX_SERVERS_TO_LIST) {
      player.sendMessage(Component.text("Usage: /queue <server>", NamedTextColor.RED));
      return;
    }
    List<Component> names = joinable.stream()
        .<Component>map(queue -> Component.text(queue.name(), NamedTextColor.GRAY)
            .clickEvent(ClickEvent.runCommand("/queue " + queue.name())))
        .toList();
    player.sendMessage(Component.text("Available queues: ", NamedTextColor.YELLOW)
        .append(Component.join(
            JoinConfiguration.separator(Component.text(", ", NamedTextColor.GRAY)), names)));
  }
}
