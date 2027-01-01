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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.network.Connections;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.timeout.ReadTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pearlwire.proxy.config.PearlWireConfiguration;
import org.pearlwire.proxy.config.ServerConnectionsConfiguration;

class ServerTimeoutsTest {

  private final VelocityServer server = mock(VelocityServer.class);
  private final VelocityConfiguration configuration = mock(VelocityConfiguration.class);
  private final ConnectedPlayer player = mock(ConnectedPlayer.class);
  private final EmbeddedChannel channel = new EmbeddedChannel();
  private boolean timedOut;

  @BeforeEach
  void setUp() {
    PearlWireConfiguration pearlWireConfiguration = mock(PearlWireConfiguration.class);
    when(pearlWireConfiguration.serverConnections())
        .thenReturn(new ServerConnectionsConfiguration(Duration.ofSeconds(6), Map.of()));
    when(this.server.getPearlWireConfiguration()).thenReturn(pearlWireConfiguration);
    when(this.server.getConfiguration()).thenReturn(this.configuration);
    setReadTimeout(30);
  }

  @AfterEach
  void tearDown() {
    this.channel.finishAndReleaseAll();
  }

  @Test
  void usesLoginTimeout() {
    connect();
    assertFalse(timesOutAfter(5));
    assertTrue(timesOutAfter(2));
  }

  @Test
  void usesReadTimeoutAfterLogin() {
    connect();
    timesOutAfter(5);
    ServerTimeouts.onLogin(this.server, this.player, this.channel.pipeline());

    assertFalse(timesOutAfter(29));
    assertTrue(timesOutAfter(2));
  }

  @Test
  void keepsClientWaitingWhileServerIsSilent() {
    connect();
    ServerTimeouts.onLogin(this.server, this.player, this.channel.pipeline());
    timesOutAfter(9);
    verify(this.player, never()).sendKeepAlive();

    timesOutAfter(2);
    verify(this.player).sendKeepAlive();
    timesOutAfter(10);
    verify(this.player, times(2)).sendKeepAlive();
    assertFalse(this.timedOut);
  }

  @Test
  void loginTimeoutIsNotLongerThanReadTimeout() {
    setReadTimeout(2);
    connect();

    assertTrue(timesOutAfter(3));
  }

  @Test
  void supportsPipelineWithoutTimeout() {
    ServerTimeouts.onLogin(this.server, this.player, this.channel.pipeline());

    assertNull(this.channel.pipeline().get(Connections.READ_TIMEOUT));
  }

  private void setReadTimeout(int seconds) {
    when(this.configuration.getReadTimeout()).thenReturn(seconds * 1000);
  }

  private void connect() {
    this.channel.pipeline()
        .addLast(Connections.READ_TIMEOUT, ServerTimeouts.forLogin(this.server))
        .addLast(new ChannelInboundHandlerAdapter() {
          @Override
          public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
            timedOut |= cause instanceof ReadTimeoutException;
          }
        });
  }

  private boolean timesOutAfter(int seconds) {
    this.channel.advanceTimeBy(seconds, TimeUnit.SECONDS);
    this.channel.runScheduledPendingTasks();
    return this.timedOut;
  }
}
