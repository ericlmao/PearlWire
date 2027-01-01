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

package com.velocitypowered.proxy.connection.backend;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.server.VelocityRegisteredServer;
import io.netty.handler.timeout.ReadTimeoutException;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BackendPlaySessionHandlerTest {

  private final VelocityConfiguration configuration = mock(VelocityConfiguration.class);
  private final ConnectedPlayer player = mock(ConnectedPlayer.class);
  private BackendPlaySessionHandler handler;

  @BeforeEach
  void setUp() {
    VelocityServer server = mock(VelocityServer.class);
    when(server.getConfiguration()).thenReturn(configuration);
    MinecraftConnection client = mock(MinecraftConnection.class);
    when(client.getActiveSessionHandler()).thenReturn(mock(ClientPlaySessionHandler.class));
    when(player.getConnection()).thenReturn(client);
    VelocityServerConnection connection = mock(VelocityServerConnection.class);
    when(connection.getPlayer()).thenReturn(player);
    when(connection.getServer()).thenReturn(mock(VelocityRegisteredServer.class));
    handler = new BackendPlaySessionHandler(server, connection);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void movesPlayerWhenServerTimesOut(boolean failover) {
    when(configuration.isFailoverOnUnexpectedServerDisconnect()).thenReturn(failover);

    handler.exception(ReadTimeoutException.INSTANCE);

    verify(player).handleConnectionException(any(), same(ReadTimeoutException.INSTANCE),
        eq(failover));
  }

  @Test
  void movesPlayerAfterOtherErrors() {
    IOException error = new IOException("Connection reset");

    handler.exception(error);

    verify(player).handleConnectionException(any(), same(error), eq(true));
  }
}
