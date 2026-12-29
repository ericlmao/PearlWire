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

import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.proxy.plugin.virtual.VelocityVirtualPlugin;

/**
 * Tells the {@link QueueManager} when players join and leave servers.
 *
 * @param manager the manager
 */
record QueueListener(QueueManager manager) {

  void register(ProxyServer server) {
    server.getEventManager().register(VelocityVirtualPlugin.INSTANCE, ServerPostConnectEvent.class,
        event -> this.manager.onServerJoin(event.getPlayer()));
    server.getEventManager().register(VelocityVirtualPlugin.INSTANCE, DisconnectEvent.class,
        PostOrder.LAST, event -> this.manager.onDisconnect(event.getPlayer()));
    server.getEventManager().register(VelocityVirtualPlugin.INSTANCE, KickedFromServerEvent.class,
        event -> {
          // A player who left their server before the new one refused them is on neither of them
          if (event.getPlayer().getCurrentServer()
              .filter(current -> current.getServer().equals(event.getServer())).isPresent()) {
            this.manager.onKick(event.getPlayer(), event.getServer(),
                event.getServerKickReason().orElse(null));
          }
        });
  }
}
