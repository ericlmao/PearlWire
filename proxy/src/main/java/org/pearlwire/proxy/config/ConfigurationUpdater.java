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

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.io.ParsingException;
import com.electronwill.nightconfig.toml.TomlFormat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Adds new settings to configuration files from older versions. It inserts them with their comments
 * into the text of the file, because saving the parsed configuration would remove comments and
 * change the formatting.
 *
 * <p>In the default configuration, every setting has to be on a single line. The comment lines right
 * above a setting or section belong to it.
 */
final class ConfigurationUpdater {

  private static final Logger logger = LogManager.getLogger(ConfigurationUpdater.class);

  private static final Pattern HEADER = Pattern.compile("\\s*\\[\\[?([^\\[\\]]+)]]?\\s*(?:#.*)?");
  private static final Pattern SETTING = Pattern.compile("([\\w-]+)\\s*=.*");
  /** The section of settings that are above the first header. */
  private static final String ROOT = "";
  private static final Object SECTION = new Object();

  private ConfigurationUpdater() {
  }

  /**
   * Adds the settings to a file that it doesn't have yet. Leaves out those that can't be added
   * without changing others.
   *
   * @param path the path of the file
   * @param defaults the text of the default configuration
   */
  static void update(Path path, String defaults) {
    try {
      String text = Files.readString(path);
      Set<String> missing = findMissing(text, defaults);
      if (missing.isEmpty()) {
        return;
      }

      String updated = addMissing(text, defaults);
      Set<String> remaining = findMissing(updated, defaults);
      if (!updated.equals(text)) {
        // Replacing the file would lose its permissions, and fails if it is mounted into a container
        Files.writeString(path, updated);
        missing.removeAll(remaining);
        logger.info("Added new settings to {}: {}", path, describe(missing));
      }
      if (!remaining.isEmpty()) {
        logger.warn("Unable to add some new settings to {}, so their default values are used. Add "
            + "them yourself to change them: {}", path, describe(remaining));
      }
    } catch (IOException | ParsingException e) {
      logger.warn("Unable to add new settings to {}, so their default values are used", path, e);
    }
  }

  /**
   * Adds the missing settings to the text of a configuration. Leaves out sections where this would
   * change other settings, for example because the text has them in an unusual format.
   *
   * @param text the text of the configuration
   * @param defaults the text of the default configuration
   * @return the new text
   */
  static String addMissing(String text, String defaults) {
    Set<String> missing = findMissing(text, defaults);
    Map<String, Object> defaultValues = flatten(defaults);
    String lineSeparator = text.contains("\r\n") ? "\r\n" : "\n";
    String updated = text;
    for (Section section : readSections(defaults)) {
      List<Item> settings = section.settings().stream()
          .filter(setting -> missing.contains(setting.path())).toList();
      String header = section.header().path();
      if (settings.isEmpty() && !missing.contains(header)) {
        continue;
      }

      List<String> lines = new ArrayList<>(updated.lines().toList());
      insert(lines, section.header(), settings);
      String candidate = String.join(lineSeparator, lines) + lineSeparator;

      Map<String, Object> expected = flatten(updated);
      for (String parent = header; !parent.equals(ROOT); parent = parentOf(parent)) {
        expected.putIfAbsent(parent, SECTION);
      }
      settings.forEach(setting ->
          expected.put(setting.path(), defaultValues.get(setting.path())));
      if (hasValues(candidate, expected)) {
        updated = candidate;
      }
    }
    return updated;
  }

  private static boolean hasValues(String text, Map<String, Object> expected) {
    try {
      return flatten(text).equals(expected);
    } catch (ParsingException e) {
      return false;
    }
  }

  /** Joins the paths, without those that are in a section that is also missing. */
  private static String describe(Set<String> paths) {
    return paths.stream().filter(path -> !paths.contains(parentOf(path)))
        .collect(Collectors.joining(", "));
  }

  private static String parentOf(String path) {
    return path.contains(".") ? path.substring(0, path.lastIndexOf('.')) : ROOT;
  }

  private static void insert(List<String> lines, Item header, List<Item> settings) {
    int headerIndex = findHeader(lines, header.path());
    List<String> added = new ArrayList<>();
    int index;
    if (headerIndex == -1 && !header.path().equals(ROOT)) {
      index = lines.size();
      if (index > 0 && !lines.getLast().isBlank()) {
        added.add("");
      }
      added.addAll(header.lines());
    } else {
      index = findEnd(lines, headerIndex);
    }

    String previous = index > 0 ? lines.get(index - 1) : "";
    for (Item setting : settings) {
      if (!added.isEmpty()) {
        previous = added.getLast();
      }
      boolean hasComment = setting.lines().size() > 1;
      if (hasComment && !previous.isBlank() && !HEADER.matcher(previous).matches()) {
        added.add("");
      }
      added.addAll(setting.lines());
    }
    if (index < lines.size() && !lines.get(index).isBlank()) {
      added.add("");
    }
    lines.addAll(index, added);
  }

  /** Returns the index of the header of a section, or -1 if there is none. */
  private static int findHeader(List<String> lines, String section) {
    for (int i = 0; i < lines.size(); i++) {
      Matcher header = HEADER.matcher(lines.get(i));
      if (header.matches() && toPath(header).equals(section)) {
        return i;
      }
    }
    return -1;
  }

  /** Returns the index after the last setting of a section. Comments below it may be about others. */
  private static int findEnd(List<String> lines, int headerIndex) {
    int end = headerIndex + 1;
    for (int i = end; i < lines.size() && !HEADER.matcher(lines.get(i)).matches(); i++) {
      String line = lines.get(i).strip();
      if (!line.isEmpty() && !line.startsWith("#")) {
        end = i + 1;
      }
    }
    return end;
  }

  private static List<Section> readSections(String defaults) {
    List<Section> sections = new ArrayList<>();
    sections.add(new Section(new Item(ROOT, List.of()), new ArrayList<>()));
    List<String> itemLines = new ArrayList<>();
    for (String line : defaults.lines().toList()) {
      if (line.isBlank()) {
        itemLines.clear();
        continue;
      }
      itemLines.add(line);

      Matcher header = HEADER.matcher(line);
      Matcher setting = SETTING.matcher(line);
      if (header.matches()) {
        Item item = new Item(toPath(header), List.copyOf(itemLines));
        sections.add(new Section(item, new ArrayList<>()));
        itemLines.clear();
      } else if (setting.matches()) {
        Section section = sections.getLast();
        String path = join(section.header().path(), setting.group(1));
        section.settings().add(new Item(path, List.copyOf(itemLines)));
        itemLines.clear();
      }
    }
    return sections;
  }

  private static Set<String> findMissing(String text, String defaults) {
    Set<String> missing = new TreeSet<>(flatten(defaults).keySet());
    missing.removeAll(flatten(text).keySet());
    return missing;
  }

  /** Returns the values of all settings by their path. Sections have a placeholder. */
  private static Map<String, Object> flatten(String text) {
    Map<String, Object> values = new LinkedHashMap<>();
    flatten(ROOT, TomlFormat.instance().createParser().parse(text), values);
    return values;
  }

  private static void flatten(String section, UnmodifiableConfig config,
      Map<String, Object> values) {
    config.valueMap().forEach((key, value) -> {
      String path = join(section, key);
      if (value instanceof UnmodifiableConfig child) {
        values.put(path, SECTION);
        flatten(path, child, values);
      } else {
        values.put(path, value);
      }
    });
  }

  private static String toPath(Matcher header) {
    return header.group(1).replaceAll("\\s", "");
  }

  private static String join(String section, String name) {
    return section.equals(ROOT) ? name : section + "." + name;
  }

  /** A header or setting, with the comment above it. */
  private record Item(String path, List<String> lines) {
  }

  private record Section(Item header, List<Item> settings) {
  }
}
