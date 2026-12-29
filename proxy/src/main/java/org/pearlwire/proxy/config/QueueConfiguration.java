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
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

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
    SectionReader reader = new SectionReader("queue", config, defaults, environment);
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
        reader.table("waiting-servers", SectionReader::lowerCase),
        reader.table("max-players", 
            value -> SectionReader.toInteger("queue.max-players", value, 0, Integer.MAX_VALUE)),
        reader.table("display-names",
            value -> SectionReader.toMiniMessage("queue.display-names", value)),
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

  private static Map<String, String> readCommands(SectionReader reader) {
    Map<String, String> commands = reader.table("commands", SectionReader::lowerCase);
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
    return servers.stream().map(SectionReader::lowerCase).distinct().toList();
  }

  private static String readNetwork(SectionReader reader) {
    String network = reader.get("redis.network");
    // The keys of the network have its name in braces
    if (network.isBlank() || network.contains("{") || network.contains("}")) {
      throw new IllegalArgumentException(
          reader.source("redis.network") + " can't be empty or contain braces");
    }
    return network;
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
}
