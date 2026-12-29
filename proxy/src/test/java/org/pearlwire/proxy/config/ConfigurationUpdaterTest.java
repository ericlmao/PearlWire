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

import com.electronwill.nightconfig.toml.TomlFormat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConfigurationUpdaterTest {

  private static final String DEFAULTS = """
      # The settings

      [first]
      # About a
      a = 1

      # About b and c
      b = "x"
      c = []

      # About the table
      [first.table]

      # About second
      [second]
      d = true
      """;

  @TempDir
  private Path directory;

  @Test
  void addsSettingsAndKeepsTheRest() {
    assertUpdate("""
        # My settings
        [second]
        d = false # off

        [first]
          c = [
            "y", # why
          ]
        # a = 5
        """, """
        # My settings
        [second]
        d = false # off

        [first]
          c = [
            "y", # why
          ]

        # About a
        a = 1

        # About b and c
        b = "x"

        # a = 5

        # About the table
        [first.table]
        """);
  }

  @Test
  void addsSettingsBeforeNextSection() {
    assertUpdate("""
        [first]
        a = 2
        b = "y"

        # My table
        [ first . table ] # here
        key = "value"
        [second]
        """, """
        [first]
        a = 2
        b = "y"
        c = []

        # My table
        [ first . table ] # here
        key = "value"
        [second]
        d = true
        """);
  }

  @Test
  void addsSectionThatOnlyHasSubsections() {
    assertUpdate("""
        [first.table]
        [second]
        d = true""", """
        [first.table]
        [second]
        d = true

        [first]
        # About a
        a = 1

        # About b and c
        b = "x"
        c = []
        """);
  }

  @Test
  void addsSettingsWithoutSection() {
    assertEquals("a = 1\n\n[first]\nb = 2\n",
        ConfigurationUpdater.addMissing("[first]\nb = 2\n", "a = 1\n[first]\nb = 1\n"));
  }

  @Test
  void keepsLineSeparators() {
    assertEquals("[second]\r\nd = false\r\ne = 1\r\n",
        ConfigurationUpdater.addMissing("[second]\r\nd = false\r\n", "[second]\nd = true\ne = 1\n"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "first = 1\n[second]\nd = false\n",
      "[first]\na = 1\nb = '''\n[second]\n'''\nc = []\n[first.table]\n",
  })
  void changesNothingIfSettingsCannotBeAdded(String text) throws IOException {
    Path path = this.directory.resolve("config.toml");
    Files.writeString(path, text);

    ConfigurationUpdater.update(path, DEFAULTS);

    assertEquals(text, Files.readString(path));
  }

  @Test
  void leavesOutSectionsInUnusualFormat() {
    assertUpdate("""
        first = {a = 2}
        """, """
        first = {a = 2}

        # About second
        [second]
        d = true
        """);
  }

  @Test
  void addsEverySettingOfPearlWire() throws IOException {
    String defaults = readPearlWireDefaults();
    List<String> lines = defaults.lines().toList();

    for (int i = 0; i < lines.size(); i++) {
      if (lines.get(i).isBlank() || lines.get(i).startsWith("#") || lines.get(i).startsWith("[")) {
        continue;
      }
      List<String> remaining = new ArrayList<>(lines);
      String removed = remaining.remove(i);
      String updated = ConfigurationUpdater.addMissing(String.join("\n", remaining), defaults);
      assertTrue(updated.lines().anyMatch(removed::equals), removed);
    }
    assertEquals(TomlFormat.instance().createParser().parse(defaults).valueMap().keySet(),
        TomlFormat.instance().createParser()
            .parse(ConfigurationUpdater.addMissing("", defaults)).valueMap()
            .keySet());
  }

  @Test
  void updatesFileWhenProxyReadsIt() throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, "# Mine\n[resource-packs]\nblock-duplicates = false\n");

    PearlWireConfiguration first = PearlWireConfiguration.read(path);
    String updated = Files.readString(path);

    assertTrue(updated.startsWith("# Mine\n[resource-packs]\nblock-duplicates = false\n\n# Some"),
        updated);
    assertTrue(updated.contains("\n[queue.redis]\nenabled = false\n"), updated);
    assertEquals(first, PearlWireConfiguration.read(path));
    assertEquals(updated, Files.readString(path));
  }

  private static void assertUpdate(String text, String expected) {
    assertEquals(expected, ConfigurationUpdater.addMissing(text, DEFAULTS));
    assertEquals(expected, ConfigurationUpdater.addMissing(expected, DEFAULTS));
  }

  private static String readPearlWireDefaults() throws IOException {
    try (InputStream stream = ConfigurationUpdaterTest.class.getClassLoader()
        .getResourceAsStream("default-pearlwire.toml")) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
