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
import com.velocitypowered.proxy.network.Connections;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.timeout.ReadTimeoutHandler;
import java.util.concurrent.TimeUnit;

/**
 * Closes connections to servers that stop responding. Servers have less time to respond while a
 * player logs in, so the proxy can try the next server soon.
 */
public final class ServerTimeouts {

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
   * @param server the proxy
   * @param pipeline the pipeline of the connection
   */
  public static void onLogin(VelocityServer server, ChannelPipeline pipeline) {
    // Plugins can change the pipeline
    if (pipeline.context(Connections.READ_TIMEOUT) != null) {
      pipeline.replace(Connections.READ_TIMEOUT, Connections.READ_TIMEOUT,
          create(server.getConfiguration().getReadTimeout()));
    }
  }

  private static ChannelHandler create(long millis) {
    return new ReadTimeoutHandler(millis, TimeUnit.MILLISECONDS);
  }
}
