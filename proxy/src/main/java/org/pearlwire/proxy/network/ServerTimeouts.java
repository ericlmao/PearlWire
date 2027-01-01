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

package org.pearlwire.proxy.network;

import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.network.Connections;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.handler.timeout.ReadTimeoutHandler;
import java.util.concurrent.TimeUnit;

/**
 * Closes connections to servers that stop responding. Servers have less time to respond while a
 * player logs in, so the proxy can try the next server soon.
 */
public final class ServerTimeouts {

  private static final String KEEP_ALIVE = "pearlwire-keep-alive";
  private static final long MAX_IDLE_MILLIS = 10_000;

  private ServerTimeouts() {
  }

  /**
   * Creates the timeout for a new connection.
   *
   * @param server the proxy
   * @return the handler for the pipeline of the connection
   */
  public static ChannelHandler forLogin(VelocityServer server) {
    long loginTimeout =
        server.getPearlWireConfiguration().serverConnections().loginTimeout().toMillis();
    return create(Math.min(loginTimeout, server.getConfiguration().getReadTimeout()));
  }

  /**
   * Switches to the normal read timeout once the server has accepted the login. During the
   * configuration, the server can be silent for longer because it waits for the player.
   *
   * <p>The client has a timeout too, which is as long as the default one of the proxy. So while the
   * server is silent, the proxy keeps the client waiting, or it would be too late to move the player
   * to another server.</p>
   *
   * @param server the proxy
   * @param player the player who has logged in
   * @param pipeline the pipeline of the connection
   */
  public static void onLogin(VelocityServer server, ConnectedPlayer player,
      ChannelPipeline pipeline) {
    // Plugins can change the pipeline
    if (pipeline.context(Connections.READ_TIMEOUT) == null) {
      return;
    }
    long readTimeout = server.getConfiguration().getReadTimeout();
    pipeline.replace(Connections.READ_TIMEOUT, Connections.READ_TIMEOUT, create(readTimeout));
    long idleTime = Math.min(readTimeout / 2, MAX_IDLE_MILLIS);
    pipeline.addBefore(Connections.READ_TIMEOUT, KEEP_ALIVE,
        new IdleStateHandler(idleTime, 0, 0, TimeUnit.MILLISECONDS) {
          @Override
          protected void channelIdle(ChannelHandlerContext context, IdleStateEvent event) {
            player.sendKeepAlive();
          }
        });
  }

  private static ChannelHandler create(long millis) {
    return new ReadTimeoutHandler(millis, TimeUnit.MILLISECONDS);
  }
}
