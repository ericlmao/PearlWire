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

package org.pearlwire.proxy.protocol.netty;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.github.benmanes.caffeine.cache.Cache;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.protocol.netty.GameSpyQueryHandler;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.socket.DatagramPacket;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

class QuerySessionLimitTest {

  private static final InetSocketAddress PROXY = new InetSocketAddress("127.0.0.1", 25565);

  @Test
  void limitsSessionsOfForgedAddresses() throws Exception {
    GameSpyQueryHandler handler = new GameSpyQueryHandler(mock(VelocityServer.class));
    EmbeddedChannel channel = new EmbeddedChannel(handler);
    for (int i = 0; i < 20_000; i++) {
      ByteBuf handshake = Unpooled.buffer().writeByte(0xFE).writeByte(0xFD).writeByte(9).writeInt(1);
      InetAddress sender = InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(i).array());
      channel.writeInbound(new DatagramPacket(handshake, PROXY, new InetSocketAddress(sender, 1)));
    }

    Field field = GameSpyQueryHandler.class.getDeclaredField("sessions");
    field.setAccessible(true);
    Cache<?, ?> sessions = (Cache<?, ?>) field.get(handler);
    sessions.cleanUp();
    assertTrue(sessions.estimatedSize() <= 10_000, "Sessions: " + sessions.estimatedSize());
    channel.finishAndReleaseAll();
  }
}
