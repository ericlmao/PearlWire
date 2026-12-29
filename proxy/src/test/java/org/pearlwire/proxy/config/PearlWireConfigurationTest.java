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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PearlWireConfigurationTest {

  @TempDir
  private Path directory;

  @Test
  void createsFileWithDefaults() throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");

    assertEquals(resourcePacks(true, true), PearlWireConfiguration.read(path));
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

    assertEquals(resourcePacks(false, false), PearlWireConfiguration.read(path));
  }

  @Test
  void usesDefaultsForMissingSettings() throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, "[resource-packs]\nblock-duplicates = false\n");

    assertEquals(resourcePacks(false, true), PearlWireConfiguration.read(path));
  }

  private static PearlWireConfiguration resourcePacks(boolean blockDuplicates,
      boolean matchObfuscated) {
    return new PearlWireConfiguration(
        new PearlWireConfiguration.ResourcePacks(blockDuplicates, matchObfuscated));
  }
}
