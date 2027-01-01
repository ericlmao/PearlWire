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
import com.velocitypowered.api.util.ServerLink;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * The {@code server-links} section.
 *
 * @param links the links in the order in which players see them
 */
public record ServerLinksConfiguration(List<Link> links) {

  private static final String SECTION = "server-links";
  private static final Set<String> SETTINGS = Set.of("label", "type", "url", "servers");

  /**
   * Finds the links that players on a server see.
   *
   * @param server the name of the server
   * @return the links
   */
  public List<Link> forServer(String server) {
    String name = server.toLowerCase(Locale.ROOT);
    return this.links.stream()
        .filter(link -> link.servers().isEmpty() || link.servers().contains(name))
        .toList();
  }

  /**
   * Reads the section.
   *
   * @param config the configuration
   * @return the section
   * @throws IllegalArgumentException if a setting has an invalid value
   */
  static ServerLinksConfiguration read(Config config) {
    Object content = config.get(SECTION);
    if (content == null) {
      return new ServerLinksConfiguration(List.of());
    }
    if (!(content instanceof UnmodifiableConfig table)) {
      throw new IllegalArgumentException(SECTION + " has to be a table");
    }
    List<Link> links = new ArrayList<>();
    table.valueMap().forEach((name, value) -> links.add(readLink(SECTION + "." + name, value)));
    return new ServerLinksConfiguration(List.copyOf(links));
  }

  private static Link readLink(String path, Object value) {
    if (!(value instanceof UnmodifiableConfig table)) {
      throw new IllegalArgumentException(path + " has to be a table with a label and a url");
    }
    Map<String, Object> settings = table.valueMap();
    for (String setting : settings.keySet()) {
      if (!SETTINGS.contains(setting)) {
        throw new IllegalArgumentException(path + "." + setting + " is not a setting");
      }
    }
    Object label = settings.get("label");
    Object type = settings.get("type");
    if ((label == null) == (type == null)) {
      throw new IllegalArgumentException(path + " needs either a label or a type");
    }
    return new Link(type == null ? null : parseType(path + ".type", type),
        label == null ? null : MiniMessage.miniMessage().deserialize(
            SectionReader.toMiniMessage(path + ".label", label)),
        parseUrl(path + ".url", settings.get("url")),
        parseServers(path + ".servers", settings.get("servers")));
  }

  private static ServerLink.Type parseType(String path, Object value) {
    return Arrays.stream(ServerLink.Type.values())
        .filter(type -> toSetting(type).equalsIgnoreCase(value.toString()))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException(path + " has to be one of "
            + Arrays.stream(ServerLink.Type.values()).map(ServerLinksConfiguration::toSetting)
                .collect(Collectors.joining(", "))));
  }

  private static String toSetting(ServerLink.Type type) {
    return type.name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  private static String parseUrl(String path, @Nullable Object value) {
    if (value instanceof String url) {
      try {
        URI uri = URI.create(url);
        // Clients ignore all other links
        if (uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme())
            || "http".equalsIgnoreCase(uri.getScheme()))) {
          return url;
        }
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException(invalidUrl(path), e);
      }
    }
    throw new IllegalArgumentException(invalidUrl(path));
  }

  private static String invalidUrl(String path) {
    return path + " has to be a link that starts with https:// or http://";
  }

  private static Set<String> parseServers(String path, @Nullable Object value) {
    if (value == null) {
      return Set.of();
    }
    if (!(value instanceof List<?> servers)) {
      throw new IllegalArgumentException(path + " has to be a list of servers");
    }
    return servers.stream().map(SectionReader::lowerCase).collect(Collectors.toUnmodifiableSet());
  }

  /**
   * A link.
   *
   * @param type what the link is for, or {@code null} if it has a label
   * @param label the text of the link, or {@code null} if it has a type
   * @param url where the link leads to
   * @param servers the names of the servers in lower case, or empty for all servers
   */
  public record Link(ServerLink.@Nullable Type type, @Nullable Component label, String url,
      Set<String> servers) {
  }
}
