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

package org.pearlwire.proxy.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.pearlwire.proxy.config.PearlWireConfiguration.ResourcePacks;

class PearlWireConfigurationTest {

  @TempDir
  private Path directory;

  @Test
  void createsFileWithDefaults() throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");

    assertEquals(new ResourcePacks(true, true), PearlWireConfiguration.read(path).resourcePacks());
    assertTrue(Files.readString(path).contains("block-duplicates = true"));
  }

  @Test
  void readsSettings() throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, """
        [resource-packs]
        block-duplicates = false
        match-obfuscated = false
        """);

    assertEquals(new ResourcePacks(false, false),
        PearlWireConfiguration.read(path).resourcePacks());
  }

  @Test
  void usesDefaultsForMissingSettings() throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, "[resource-packs]\nblock-duplicates = false\n");

    assertEquals(new ResourcePacks(false, true),
        PearlWireConfiguration.read(path).resourcePacks());
  }

  @Test
  void readsQueueSettings() throws IOException {
    QueueConfiguration queue = readQueue("""
        [queue]
        send-interval = 2
        retry-delay = 0.5
        removal-reasons = ["Banned"]
        [queue.commands]
        KitPvP = "KitPvP"
        [queue.groups]
        lobby = ["Lobby-1", "lobby-2"]
        [queue.max-players]
        "1.21" = 50
        [queue.redis]
        password = "secret"
        [queue.messages]
        left = ""
        """);

    assertEquals(Duration.ofSeconds(2), queue.sendInterval());
    assertEquals(Duration.ofMillis(500), queue.retryDelay());
    assertEquals(List.of("banned"), queue.removalReasons());
    assertEquals(Map.of("kitpvp", "kitpvp"), queue.commands());
    assertEquals(Map.of("lobby", List.of("lobby-1", "lobby-2")), queue.groups());
    assertEquals(Map.of("1.21", 50), queue.maxPlayers());
    assertEquals("secret", queue.redis().password());
    assertFalse(queue.toString().contains("secret"));
    assertEquals("", queue.messages().get("left"));
  }

  @Test
  void usesDefaultsForMissingQueueSettings() throws IOException {
    QueueConfiguration defaults = PearlWireConfiguration
        .read(this.directory.resolve("new.toml")).queue();

    assertEquals(defaults, readQueue(""));
    assertTrue(defaults.enabled());
    assertFalse(defaults.redis().enabled());
    assertFalse(defaults.messages().get("joined").isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "queue.send-interval = -1",
      "queue.send-interval = \"1\"",
      "queue.max-priority = 1001",
      "queue.max-attempts = 1.5",
      "queue.enabled = \"yes\"",
      "queue.commands = \"kitpvp\"",
      "queue.commands.\"kit pvp\" = \"kitpvp\"",
      "queue.groups.lobby = []",
      "queue.groups.lobby = \"lobby-1\"",
      "queue.redis.port = 0",
      "queue.display-names.kitpvp = \"§6KitPvP\"",
      "queue.messages.left = \"§6Left\"",
      "queue.redis.network = \"a{b}\"",
  })
  void rejectsInvalidQueueSettings(String setting) {
    assertThrows(IllegalArgumentException.class, () -> readQueue(setting));
  }

  private QueueConfiguration readQueue(String text) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, text);
    return PearlWireConfiguration.read(path).queue();
  }
}
