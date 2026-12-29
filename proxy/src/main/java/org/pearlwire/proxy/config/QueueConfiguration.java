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
import java.util.regex.Pattern;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.ParsingException;

/**
 * The {@code queue} section of {@code pearlwire.toml}. The names of queues and servers are in lower
 * case.
 *
 * @param enabled whether players can queue for servers
 * @param requirePermission whether players need a permission for each queue
 * @param sendInterval the time between two players that a queue sends
 * @param maxAttempts how often the proxy tries to connect a player, or 0 for no limit
 * @param retryDelay the time between two attempts
 * @param reconnectGrace how long players keep their place after they disconnect
 * @param maxPriority the highest priority that the proxy checks
 * @param removalReasons parts of the kick reasons that remove a player from the queue
 * @param requeueOnKick whether players that a server kicks join its queue
 * @param requeueReasons parts of the kick reasons this applies to, or empty for all
 * @param actionBar whether players see their place in the action bar
 * @param messageInterval the time between two chat messages with the place, or 0 for none
 * @param commands the queues by the command that joins them
 * @param groups the servers by the queue that is for all of them
 * @param waitingServers the queues by the server whose players join them
 * @param maxPlayers the player limits by server
 * @param displayNames the names that players see by queue or server
 * @param redis the {@code queue.redis} section
 * @param messages the messages by their name
 */
public record QueueConfiguration(
    boolean enabled,
    boolean requirePermission,
    Duration sendInterval,
    int maxAttempts,
    Duration retryDelay,
    Duration reconnectGrace,
    int maxPriority,
    List<String> removalReasons,
    boolean requeueOnKick,
    List<String> requeueReasons,
    boolean actionBar,
    Duration messageInterval,
    Map<String, String> commands,
    Map<String, List<String>> groups,
    Map<String, String> waitingServers,
    Map<String, Integer> maxPlayers,
    Map<String, String> displayNames,
    Redis redis,
    Map<String, String> messages) {

  /** The highest priority that {@code max-priority} can have. */
  public static final int PRIORITY_LIMIT = 1000;

  private static final int MAX_SECONDS = 24 * 60 * 60;
  private static final Pattern COMMAND = Pattern.compile("[^\\s/]+");

  /**
   * Reads the section.
   *
   * @param config the configuration
   * @param defaults the default configuration, for settings that are missing
   * @param environment the environment variables, which replace settings of {@code queue.redis}
   * @return the section
   * @throws IllegalArgumentException if a setting has an invalid value
   */
  static QueueConfiguration read(Config config, Config defaults,
      Map<String, String> environment) {
    Reader reader = new Reader(config, defaults, environment);
    return new QueueConfiguration(
        reader.get("enabled"),
        reader.get("require-permission"),
        reader.seconds("send-interval"),
        reader.integer("max-attempts", 0, Integer.MAX_VALUE),
        reader.seconds("retry-delay"),
        reader.seconds("reconnect-grace"),
        reader.integer("max-priority", 0, PRIORITY_LIMIT),
        reader.lowerCaseList("removal-reasons"),
        reader.get("requeue-on-kick"),
        reader.lowerCaseList("requeue-reasons"),
        reader.get("action-bar"),
        reader.seconds("message-interval"),
        readCommands(reader),
        reader.table("groups", QueueConfiguration::readGroup),
        reader.table("waiting-servers", QueueConfiguration::lowerCase),
        reader.table("max-players", 
            value -> toInteger("queue.max-players", value, 0, Integer.MAX_VALUE)),
        reader.table("display-names", value -> toMiniMessage("display-names", value)),
        new Redis(
            reader.get("redis.enabled"),
            reader.get("redis.host"),
            reader.integer("redis.port", 1, 65535),
            reader.get("redis.username"),
            reader.get("redis.password"),
            reader.integer("redis.database", 0, Integer.MAX_VALUE),
            reader.get("redis.tls"),
            readNetwork(reader)),
        reader.messages());
  }

  private static Map<String, String> readCommands(Reader reader) {
    Map<String, String> commands = reader.table("commands", QueueConfiguration::lowerCase);
    for (String command : commands.keySet()) {
      if (!COMMAND.matcher(command).matches()) {
        throw new IllegalArgumentException("queue.commands contains \"" + command
            + "\", but commands can't have spaces or slashes");
      }
    }
    return commands;
  }

  private static List<String> readGroup(Object value) {
    if (!(value instanceof List<?> servers) || servers.isEmpty()) {
      throw new IllegalArgumentException("Every group in queue.groups needs a list of servers");
    }
    return servers.stream().map(QueueConfiguration::lowerCase).distinct().toList();
  }

  private static String readNetwork(Reader reader) {
    String network = reader.get("redis.network");
    // The keys of the network have its name in braces
    if (network.isBlank() || network.contains("{") || network.contains("}")) {
      throw new IllegalArgumentException(
          reader.source("redis.network") + " can't be empty or contain braces");
    }
    return network;
  }

  private static String lowerCase(Object value) {
    return value.toString().toLowerCase(Locale.ROOT);
  }

  private static String toMiniMessage(String name, Object value) {
    try {
      MiniMessage.miniMessage().deserialize(value.toString());
      return value.toString();
    } catch (ParsingException e) {
      throw new IllegalArgumentException(
          "queue." + name + " is not valid MiniMessage: " + e.getMessage(), e);
    }
  }

  private static int toInteger(String source, Object value, int min, int max) {
    if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())
        || number.doubleValue() < min || number.doubleValue() > max) {
      throw new IllegalArgumentException(
          source + " has to be a whole number from " + min + " to " + max);
    }
    return number.intValue();
  }

  /**
   * The {@code queue.redis} section.
   *
   * @param enabled whether the proxy shares its queues through Redis
   * @param host the host of the Redis server
   * @param port the port of the Redis server
   * @param username the user, or empty for the default one
   * @param password the password, or empty for none
   * @param database the number of the database
   * @param tls whether to encrypt the connection
   * @param network the name that the proxies with the same queues have in common
   */
  public record Redis(boolean enabled, String host, int port, String username, String password,
      int database, boolean tls, String network) {

    @Override
    public String toString() {
      return "Redis[enabled=" + this.enabled + ", host=" + this.host + ", port=" + this.port
          + ", database=" + this.database + ", tls=" + this.tls + ", network=" + this.network + "]";
    }
  }

  private record Reader(Config config, Config defaults, Map<String, String> environment) {

    private static final String REDIS = "redis.";

    private <T> T get(String name) {
      String path = "queue." + name;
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

    private static String variable(String name) {
      return "PEARLWIRE_QUEUE_" + name.replace('.', '_').toUpperCase(Locale.ROOT);
    }

    /** Returns the name of the environment variable or setting that has the value. */
    private String source(String name) {
      return isInEnvironment(name) ? variable(name) : "queue." + name;
    }

    private static Class<?> kindOf(Object value) {
      return value instanceof List ? List.class : value.getClass();
    }

    private int integer(String name, int min, int max) {
      return toInteger(source(name), get(name), min, max);
    }

    private Duration seconds(String name) {
      Object value = get(name);
      if (!(value instanceof Number number)
          || !(number.doubleValue() >= 0 && number.doubleValue() <= MAX_SECONDS)) {
        throw new IllegalArgumentException(
            "queue." + name + " has to be a number of seconds from 0 to " + MAX_SECONDS);
      }
      return Duration.ofMillis(Math.round(number.doubleValue() * 1000));
    }

    private List<String> lowerCaseList(String name) {
      List<?> values = get(name);
      return values.stream().map(QueueConfiguration::lowerCase).toList();
    }

    private <T> Map<String, T> table(String name, Function<Object, T> parser) {
      Object section = this.config.get("queue." + name);
      Map<String, T> table = new LinkedHashMap<>();
      if (section instanceof UnmodifiableConfig entries) {
        entries.valueMap().forEach((key, value) -> table.put(lowerCase(key), parser.apply(value)));
      } else if (section != null) {
        throw new IllegalArgumentException("queue." + name + " has to be a table");
      }
      return Map.copyOf(table);
    }

    private Map<String, String> messages() {
      Map<String, String> messages = new LinkedHashMap<>();
      UnmodifiableConfig defaultMessages = this.defaults.get("queue.messages");
      for (String name : defaultMessages.valueMap().keySet()) {
        messages.put(name, toMiniMessage("messages." + name, get("messages." + name)));
      }
      return Map.copyOf(messages);
    }
  }
}
