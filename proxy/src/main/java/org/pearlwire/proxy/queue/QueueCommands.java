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

import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.command.VelocityCommandManager;
import com.velocitypowered.proxy.plugin.virtual.VelocityVirtualPlugin;
import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.pearlwire.proxy.command.builtin.LeaveQueueCommand;
import org.pearlwire.proxy.command.builtin.QueueAdminCommand;
import org.pearlwire.proxy.command.builtin.QueueCommand;
import org.pearlwire.proxy.config.QueueConfiguration;

/**
 * Registers the commands of the queues.
 */
final class QueueCommands {

  private static final Logger logger = LogManager.getLogger(QueueCommands.class);

  private final VelocityServer server;
  private final QueueManager queues;
  private final List<CommandMeta> registered = new ArrayList<>();

  QueueCommands(VelocityServer server, QueueManager queues) {
    this.server = server;
    this.queues = queues;
  }

  /**
   * Replaces the commands with those of a new configuration.
   *
   * @param configuration the configuration
   */
  synchronized void reload(QueueConfiguration configuration) {
    VelocityCommandManager manager = this.server.getCommandManager();
    for (CommandMeta meta : this.registered) {
      // A plugin may have replaced the command
      if (meta.getAliases().stream().allMatch(alias -> manager.getCommandMeta(alias) == meta)) {
        manager.unregister(meta);
      }
    }
    this.registered.clear();
    if (!configuration.enabled()) {
      return;
    }

    register(QueueCommand.create(this.queues));
    register(LeaveQueueCommand.create(this.queues));
    register(QueueAdminCommand.create(this.server, this.queues));
    configuration.commands().forEach((command, queue) -> {
      if (this.queues.findQueue(queue).isEmpty()) {
        logger.warn("/{} is for the queue {}, but there is no server or group with this name.",
            command, queue);
      }
      register(QueueCommand.createShortcut(this.queues, command, queue));
    });
  }

  private void register(BrigadierCommand command) {
    VelocityCommandManager manager = this.server.getCommandManager();
    String name = command.getNode().getName();
    if (manager.hasCommand(name)) {
      logger.warn("The server queues can't use /{} because the command already exists.", name);
      return;
    }
    CommandMeta meta = manager.metaBuilder(command).plugin(VelocityVirtualPlugin.INSTANCE).build();
    manager.register(meta, command);
    this.registered.add(meta);
  }
}
