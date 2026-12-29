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

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.ParsingException;

/**
 * Reads and checks the settings of a section of {@code pearlwire.toml}. The methods throw an
 * {@link IllegalArgumentException} if a setting has an invalid value.
 *
 * @param section the name of the section
 * @param config the configuration
 * @param defaults the default configuration, for settings that are missing
 * @param environment the environment variables, which replace settings for Redis
 */
record SectionReader(String section, Config config, Config defaults,
    Map<String, String> environment) {

  private static final int MAX_SECONDS = 24 * 60 * 60;
  private static final String REDIS = "redis.";

  <T> T get(String name) {
    String path = path(name);
    T defaultValue = this.defaults.get(path);
    if (isInEnvironment(name)) {
      @SuppressWarnings("unchecked") // The value has the type of the default value
      T value = (T) parseVariable(variable(name), defaultValue);
      return value;
    }
    T value = this.config.getOrElse(path, defaultValue);
    if (!(defaultValue instanceof Number)
        && !kindOf(defaultValue).isInstance(value)) {
      throw new IllegalArgumentException(path + " has the wrong type, use a value like "
          + defaultValue);
    }
    return value;
  }

  private Object parseVariable(String variable, Object defaultValue) {
    String value = this.environment.get(variable);
    if (defaultValue instanceof Boolean) {
      return switch (value.strip().toLowerCase(Locale.ROOT)) {
        case "true" -> true;
        case "false" -> false;
        default -> throw new IllegalArgumentException(variable + " has to be true or false");
      };
    }
    if (defaultValue instanceof Number) {
      try {
        return Integer.valueOf(value.strip());
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException(variable + " has to be a whole number", e);
      }
    }
    return value;
  }

  /** Checks if an environment variable replaces a setting. Empty variables don't. */
  private boolean isInEnvironment(String name) {
    return name.startsWith(REDIS) && !this.environment.getOrDefault(variable(name), "").isEmpty();
  }

  private String variable(String name) {
    return "PEARLWIRE_" + path(name).replace('.', '_').replace('-', '_').toUpperCase(Locale.ROOT);
  }

  /** Returns the name of the environment variable or setting that has the value. */
  String source(String name) {
    return isInEnvironment(name) ? variable(name) : path(name);
  }

  private static Class<?> kindOf(Object value) {
    return value instanceof List ? List.class : value.getClass();
  }

  int integer(String name, int min, int max) {
    return toInteger(source(name), get(name), min, max);
  }

  Duration seconds(String name) {
    Object value = get(name);
    if (!(value instanceof Number number)
        || !(number.doubleValue() >= 0 && number.doubleValue() <= MAX_SECONDS)) {
      throw new IllegalArgumentException(
          path(name) + " has to be a number of seconds from 0 to " + MAX_SECONDS);
    }
    return Duration.ofMillis(Math.round(number.doubleValue() * 1000));
  }

  List<String> lowerCaseList(String name) {
    List<?> values = get(name);
    return values.stream().map(SectionReader::lowerCase).toList();
  }

  /** Reads a text that players see. It uses the MiniMessage format. */
  String miniMessage(String name) {
    return toMiniMessage(path(name), get(name));
  }

  <T> Map<String, T> table(String name, Function<Object, T> parser) {
    Object content = this.config.get(path(name));
    Map<String, T> table = new LinkedHashMap<>();
    if (content instanceof UnmodifiableConfig entries) {
      entries.valueMap().forEach((key, value) -> table.put(lowerCase(key), parser.apply(value)));
    } else if (content != null) {
      throw new IllegalArgumentException(path(name) + " has to be a table");
    }
    return Map.copyOf(table);
  }

  Map<String, String> messages() {
    Map<String, String> messages = new LinkedHashMap<>();
    UnmodifiableConfig defaultMessages = this.defaults.get(path("messages"));
    for (String name : defaultMessages.valueMap().keySet()) {
      messages.put(name, miniMessage("messages." + name));
    }
    return Map.copyOf(messages);
  }

  private String path(String name) {
    return this.section + "." + name;
  }

  static String lowerCase(Object value) {
    return value.toString().toLowerCase(Locale.ROOT);
  }

  static String toMiniMessage(String source, Object value) {
    try {
      MiniMessage.miniMessage().deserialize(value.toString());
      return value.toString();
    } catch (ParsingException e) {
      throw new IllegalArgumentException(
          source + " is not valid MiniMessage: " + e.getMessage(), e);
    }
  }

  static int toInteger(String source, Object value, int min, int max) {
    if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())
        || number.doubleValue() < min || number.doubleValue() > max) {
      throw new IllegalArgumentException(
          source + " has to be a whole number from " + min + " to " + max);
    }
    return number.intValue();
  }
}
