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
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.pearlwire.proxy.queue.QueueManager;
import org.pearlwire.proxy.queue.QueuePermissions;
import org.pearlwire.proxy.queue.ServerQueue;

/**
 * Implements the {@code /queueadmin} command.
 */
public final class QueueAdminCommand {

  private static final String QUEUE_ARG = "queue";
  private static final String PLAYER_ARG = "player";
  private static final int MAX_NAMES = 50;

  private final ProxyServer server;
  private final QueueManager queues;

  private QueueAdminCommand(ProxyServer server, QueueManager queues) {
    this.server = server;
    this.queues = queues;
  }

  /**
   * Creates the command.
   *
   * @param server the proxy
   * @param queues the queues
   * @return the command
   */
  public static BrigadierCommand create(ProxyServer server, QueueManager queues) {
    return new QueueAdminCommand(server, queues).build();
  }

  private BrigadierCommand build() {
    return new BrigadierCommand(BrigadierCommand.literalArgumentBuilder("queueadmin")
        .requires(QueuePermissions::canManage)
        .executes(context -> {
          reply(context, "Usage: /queueadmin list [queue], add <player> <queue>, remove <player>, "
              + "pause <queue>, resume <queue>", NamedTextColor.YELLOW);
          return Command.SINGLE_SUCCESS;
        })
        .then(literal("list")
            .executes(context -> list(context, this.queues.queues(), 0))
            .then(queueArgument().executes(context -> withQueue(context,
                queue -> list(context, List.of(queue), MAX_NAMES)))))
        .then(literal("add").then(playerArgument().then(queueArgument().executes(this::add))))
        .then(literal("remove").then(playerArgument().executes(this::remove)))
        .then(literal("pause").then(queueArgument()
            .executes(context -> withQueue(context, queue -> setPaused(context, queue, true)))))
        .then(literal("resume").then(queueArgument()
            .executes(context -> withQueue(context, queue -> setPaused(context, queue, false))))));
  }

  private static LiteralArgumentBuilder<CommandSource> literal(String name) {
    return BrigadierCommand.literalArgumentBuilder(name);
  }

  private RequiredArgumentBuilder<CommandSource, String> queueArgument() {
    SuggestionProvider<CommandSource> suggestions = (context, builder) -> {
      this.queues.queues().stream()
          .filter(queue -> queue.id().startsWith(builder.getRemainingLowerCase()))
          .forEach(queue -> builder.suggest(queue.name()));
      return builder.buildFuture();
    };
    return BrigadierCommand.requiredArgumentBuilder(QUEUE_ARG, StringArgumentType.word())
        .suggests(suggestions);
  }

  private RequiredArgumentBuilder<CommandSource, String> playerArgument() {
    return BrigadierCommand.requiredArgumentBuilder(PLAYER_ARG, StringArgumentType.word())
        .suggests((context, builder) -> {
          this.server.matchPlayer(builder.getRemaining())
              .forEach(player -> builder.suggest(player.getUsername()));
          return builder.buildFuture();
        });
  }

  private int withQueue(CommandContext<CommandSource> context, Consumer<ServerQueue> action) {
    String name = StringArgumentType.getString(context, QUEUE_ARG);
    Optional<ServerQueue> queue = this.queues.findQueue(name);
    queue.ifPresentOrElse(action,
        () -> reply(context, "There is no queue called " + name + ".", NamedTextColor.RED));
    return queue.isPresent() ? Command.SINGLE_SUCCESS : 0;
  }

  private int list(CommandContext<CommandSource> context, List<ServerQueue> listed,
      int maxNames) {
    handle(context, this.queues.list(listed, maxNames), listings -> {
      if (listings.isEmpty()) {
        reply(context, "Nobody is waiting.", NamedTextColor.YELLOW);
      }
      for (QueueManager.Listing listing : listings) {
        List<String> names = listing.players().names();
        String text = listing.queue().name() + (listing.paused() ? " (paused)" : "") + ": "
            + listing.players().size() + " waiting";
        if (!names.isEmpty()) {
          text += " - " + String.join(", ", names)
              + (listing.players().size() > names.size() ? ", ..." : "");
        }
        reply(context, text, NamedTextColor.YELLOW);
      }
    });
    return Command.SINGLE_SUCCESS;
  }

  private int add(CommandContext<CommandSource> context) {
    String name = StringArgumentType.getString(context, PLAYER_ARG);
    Optional<Player> player = this.server.getPlayer(name);
    if (player.isEmpty()) {
      reply(context, name + " is not on this proxy.", NamedTextColor.RED);
      return 0;
    }
    return withQueue(context, queue -> handle(context, this.queues.add(player.get(), queue),
        ignored -> reply(context, player.get().getUsername() + " is now in the queue for "
            + queue.name() + ".", NamedTextColor.GREEN)));
  }

  private int remove(CommandContext<CommandSource> context) {
    String name = StringArgumentType.getString(context, PLAYER_ARG);
    handle(context, this.queues.kick(name), queue -> {
      if (queue.isPresent()) {
        reply(context, name + " was removed from the queue for " + queue.get() + ".",
            NamedTextColor.GREEN);
      } else {
        reply(context, name + " is not in a queue.", NamedTextColor.RED);
      }
    });
    return Command.SINGLE_SUCCESS;
  }

  private void setPaused(CommandContext<CommandSource> context, ServerQueue queue,
      boolean paused) {
    handle(context, this.queues.setPaused(queue.id(), paused), ignored -> reply(context,
        "The queue for " + queue.name() + (paused ? " is now paused." : " is no longer paused."),
        NamedTextColor.GREEN));
  }

  private static <T> void handle(CommandContext<CommandSource> context,
      CompletableFuture<T> operation, Consumer<T> action) {
    operation.whenComplete((result, failure) -> {
      if (failure == null) {
        action.accept(result);
      } else {
        reply(context, "The queues are not available. Check the console for details.",
            NamedTextColor.RED);
      }
    });
  }

  private static void reply(CommandContext<CommandSource> context, String text,
      NamedTextColor color) {
    context.getSource().sendMessage(Component.text(text, color));
  }
}
