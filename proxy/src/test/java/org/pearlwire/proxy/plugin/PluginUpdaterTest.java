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

package org.pearlwire.proxy.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.velocitypowered.api.proxy.ProxyServer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

class PluginUpdaterTest {

  @TempDir
  private Path plugins;
  private Path updates;

  @BeforeEach
  void createUpdateFolder() throws IOException {
    this.updates = Files.createDirectory(this.plugins.resolve("update"));
  }

  @Test
  void replacesPluginWithSameId() throws IOException {
    jar(this.plugins.resolve("example-1.jar"), "example", "1");
    jar(this.plugins.resolve("other.jar"), "other", "1");
    jar(this.updates.resolve("example-2.jar"), "example", "2");

    installUpdates("update");

    assertEquals(Map.of("example-2.jar", "2", "other.jar", "1"), versions(this.plugins));
    assertEquals(Map.of(), versions(this.updates));
  }

  @Test
  void replacesPluginWithSameFileName() throws IOException {
    jar(this.plugins.resolve("example.jar"), "example", "1");
    jar(this.updates.resolve("example.jar"), "example", "2");

    installUpdates("update");

    assertEquals(Map.of("example.jar", "2"), versions(this.plugins));
    assertEquals(Map.of(), versions(this.updates));
  }

  @Test
  void doesNotOverwriteOtherPlugin() throws IOException {
    jar(this.plugins.resolve("example.jar"), "example", "1");
    jar(this.plugins.resolve("other.jar"), "other", "1");
    jar(this.updates.resolve("other.jar"), "example", "2");

    installUpdates("update");

    assertEquals(Map.of("example.jar", "2", "other.jar", "1"), versions(this.plugins));
  }

  @Test
  void keepsUpdatesThatDoNotMatchOnePlugin() throws IOException {
    jar(this.plugins.resolve("example.jar"), "example", "1");
    jar(this.updates.resolve("example-2.jar"), "example", "2");
    jar(this.updates.resolve("example-3.jar"), "example", "3");
    jar(this.updates.resolve("new.jar"), "new", "1");

    installUpdates("update");

    assertEquals(Map.of("example.jar", "1"), versions(this.plugins));
    assertEquals(Map.of("example-2.jar", "2", "example-3.jar", "3", "new.jar", "1"),
        versions(this.updates));
  }

  @Test
  void keepsPluginThatIsInstalledTwice() throws IOException {
    jar(this.plugins.resolve("example-1.jar"), "example", "1");
    jar(this.plugins.resolve("example-2.jar"), "example", "2");
    jar(this.updates.resolve("example-3.jar"), "example", "3");

    installUpdates("update");

    assertEquals(Map.of("example-1.jar", "1", "example-2.jar", "2"), versions(this.plugins));
    assertEquals(Map.of("example-3.jar", "3"), versions(this.updates));
  }

  @Test
  void keepsPluginsIfUpdateFolderIsPluginFolder() throws IOException {
    jar(this.plugins.resolve("example.jar"), "example", "1");

    installUpdates(".");

    assertEquals(Map.of("example.jar", "1"), versions(this.plugins));
  }

  @Test
  void invalidFolderNameDoesNotThrow() throws IOException {
    jar(this.plugins.resolve("example.jar"), "example", "1");

    installUpdates("\0");

    assertEquals(Map.of("example.jar", "1"), versions(this.plugins));
  }

  @Test
  void ignoresIncompleteUpdate() throws IOException {
    jar(this.plugins.resolve("example.jar"), "example", "1");
    jar(this.plugins.resolve("other.jar"), "other", "1");
    Path incomplete = this.updates.resolve("example.jar");
    jar(incomplete, "example", "2");
    byte[] content = Files.readAllBytes(incomplete);
    Files.write(incomplete, Arrays.copyOf(content, content.length - 30));
    jar(this.updates.resolve("other.jar"), "other", "2");

    installUpdates("update");

    assertEquals(Map.of("example.jar", "1", "other.jar", "2"), versions(this.plugins));
  }

  @Test
  void doesNothingWithoutFolder() throws IOException {
    jar(this.plugins.resolve("example.jar"), "example", "1");
    jar(this.updates.resolve("example.jar"), "example", "2");

    installUpdates("");
    installUpdates("missing");

    assertEquals(Map.of("example.jar", "1"), versions(this.plugins));
    assertEquals(Map.of("example.jar", "2"), versions(this.updates));
  }

  private void installUpdates(String folder) {
    new PluginUpdater(Mockito.mock(ProxyServer.class), this.plugins).installUpdates(folder);
  }

  private static void jar(Path path, String id, String version) throws IOException {
    try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(path))) {
      out.putNextEntry(new JarEntry("velocity-plugin.json"));
      out.write("{\"id\":\"%s\",\"main\":\"Main\"}".formatted(id)
          .getBytes(StandardCharsets.UTF_8));
      out.putNextEntry(new JarEntry("version"));
      out.write(version.getBytes(StandardCharsets.UTF_8));
    }
  }

  /** Returns the version of each file in a directory by its name. */
  private static Map<String, String> versions(Path directory) throws IOException {
    Map<String, String> versions = new TreeMap<>();
    try (Stream<Path> files = Files.list(directory)) {
      for (Path path : files.filter(Files::isRegularFile).toList()) {
        try (JarFile jar = new JarFile(path.toFile());
            InputStream in = jar.getInputStream(jar.getEntry("version"))) {
          versions.put(path.getFileName().toString(),
              new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
      }
    }
    return versions;
  }
}
