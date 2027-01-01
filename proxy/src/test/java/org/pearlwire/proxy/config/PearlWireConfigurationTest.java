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

import com.velocitypowered.api.util.ServerLink;
import com.velocitypowered.proxy.config.PlayerInfoForwarding;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.pearlwire.proxy.config.LoadBalancingConfiguration.Strategy;
import org.pearlwire.proxy.config.PearlWireConfiguration.ResourcePacks;
import org.pearlwire.proxy.config.ServerLinksConfiguration.Link;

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
  void readsLoadBalancingSettings() throws IOException {
    assertEquals(new LoadBalancingConfiguration(Strategy.RANDOM, List.of("lobby-1", "lobby-2")),
        readLoadBalancing("""
            servers = ["Lobby-1", "lobby-2", "lobby-1"]
            strategy = "random"
            """));
  }

  @Test
  void loadBalancingIsOffByDefault() throws IOException {
    LoadBalancingConfiguration defaults = PearlWireConfiguration
        .read(this.directory.resolve("new.toml")).loadBalancing();

    assertEquals(new LoadBalancingConfiguration(Strategy.LEAST_FULL, List.of()), defaults);
    assertEquals(defaults, readLoadBalancing(""));
  }

  @ParameterizedTest
  @ValueSource(strings = {"strategy = \"FULLEST\"", "strategy = 1", "servers = \"lobby\""})
  void rejectsInvalidLoadBalancingSettings(String setting) {
    assertThrows(IllegalArgumentException.class, () -> readLoadBalancing(setting));
  }

  private LoadBalancingConfiguration readLoadBalancing(String settings) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, "[load-balancing]\n" + settings);
    return PearlWireConfiguration.read(path).loadBalancing();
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

  @Test
  void prefersEnvironmentForRedis() throws IOException {
    Map<String, String> environment = Map.of(
        "PEARLWIRE_QUEUE_REDIS_ENABLED", "TRUE",
        "PEARLWIRE_QUEUE_REDIS_HOST", "redis.example",
        "PEARLWIRE_QUEUE_REDIS_PORT", "6380",
        "PEARLWIRE_QUEUE_REDIS_USERNAME", "proxy",
        "PEARLWIRE_QUEUE_REDIS_PASSWORD", " from environment ",
        "PEARLWIRE_QUEUE_REDIS_DATABASE", "2",
        "PEARLWIRE_QUEUE_REDIS_TLS", "true",
        "PEARLWIRE_QUEUE_REDIS_NETWORK", "eu");
    QueueConfiguration.Redis expected = new QueueConfiguration.Redis(true, "redis.example", 6380,
        "proxy", " from environment ", 2, true, "eu");

    assertEquals(expected, readQueue("", environment).redis());
    assertEquals(expected, readQueue("""
        [queue.redis]
        enabled = false
        host = "10.0.0.5"
        port = 1234
        username = "file"
        password = "file"
        database = 1
        tls = false
        network = "file"
        """, environment).redis());
  }

  @Test
  void usesFileForMissingAndEmptyVariables() throws IOException {
    QueueConfiguration queue = readQueue("""
        [queue]
        enabled = false
        [queue.redis]
        host = "10.0.0.5"
        port = 1234
        password = "file"
        """, Map.of(
        "PEARLWIRE_QUEUE_ENABLED", "true",
        "PEARLWIRE_QUEUE_REDIS_PORT", "",
        "PEARLWIRE_QUEUE_REDIS_PASSWORD", ""));

    assertFalse(queue.enabled());
    assertEquals("10.0.0.5", queue.redis().host());
    assertEquals(1234, queue.redis().port());
    assertEquals("file", queue.redis().password());
  }

  @Test
  void doesNotWriteEnvironmentToFile() throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");

    PearlWireConfiguration.read(path, Map.of("PEARLWIRE_QUEUE_REDIS_PASSWORD", "from environment"));

    assertFalse(Files.readString(path).contains("from environment"));
  }

  @ParameterizedTest
  @CsvSource({
      "PEARLWIRE_QUEUE_REDIS_PORT, tcp://10.0.0.5:6379",
      "PEARLWIRE_QUEUE_REDIS_PORT, 65536",
      "PEARLWIRE_QUEUE_REDIS_DATABASE, -1",
      "PEARLWIRE_QUEUE_REDIS_TLS, yes",
      "PEARLWIRE_QUEUE_REDIS_NETWORK, a{b}",
  })
  void rejectsInvalidVariables(String variable, String value) {
    IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
        () -> readQueue("", Map.of(variable, value)));

    assertTrue(exception.getMessage().startsWith(variable), exception.getMessage());
  }

  @Test
  void readsServerNotifierSettings() throws IOException {
    assertEquals(new ServerNotifierConfiguration(false, Duration.ofSeconds(30), 1, "", "<server>"),
        readServerNotifier("""
            [server-notifier]
            enabled = false
            check-interval = 30
            failed-checks = 1
            [server-notifier.messages]
            online = ""
            offline = "<server>"
            """));
  }

  @Test
  void usesDefaultsForMissingServerNotifierSettings() throws IOException {
    ServerNotifierConfiguration defaults = PearlWireConfiguration
        .read(this.directory.resolve("new.toml")).serverNotifier();

    assertEquals(defaults, readServerNotifier(""));
    assertTrue(defaults.enabled());
    assertTrue(defaults.onlineMessage().contains("<server>"));
    assertTrue(defaults.offlineMessage().contains("<server>"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "server-notifier.enabled = \"yes\"",
      "server-notifier.check-interval = 0",
      "server-notifier.failed-checks = 0",
      "server-notifier.messages.online = \"§aOnline\"",
      "server-notifier.messages.offline = 1",
  })
  void rejectsInvalidServerNotifierSettings(String setting) {
    IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
        () -> readServerNotifier(setting));

    assertTrue(exception.getMessage().startsWith("server-notifier."), exception.getMessage());
  }

  @Test
  void readsUpdateFolder() throws IOException {
    assertEquals("update", readUpdateFolder(""));
    assertEquals("new", readUpdateFolder("plugins.update-folder = \"new\""));
    assertEquals("", readUpdateFolder("plugins.update-folder = \"\""));
  }

  @ParameterizedTest
  @ValueSource(strings = {"1", "'.'", "'..'", "'../update'", "'/update'", "'a\\b'", "' '"})
  void rejectsInvalidUpdateFolder(String value) {
    IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
        () -> readUpdateFolder("plugins.update-folder = " + value));

    assertTrue(exception.getMessage().startsWith("plugins.update-folder"), exception.getMessage());
  }

  @Test
  void readsFloodLimits() throws IOException {
    assertEquals(new FloodLimitsConfiguration(1024, 4096, 256, 128), readFloodLimits(""));
    assertEquals(new FloodLimitsConfiguration(1, 2, 3, 4), readFloodLimits("""
        [flood-limits]
        plugin-messages = 1
        plugin-message-size = 2
        chat-packets = 3
        backend-pings = 4
        """));
    assertThrows(IllegalArgumentException.class,
        () -> readFloodLimits("flood-limits.chat-packets = 0"));
  }

  private FloodLimitsConfiguration readFloodLimits(String text) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, text);
    return PearlWireConfiguration.read(path).floodLimits();
  }

  @Test
  void readsServerConnections() throws IOException {
    assertEquals(new ServerConnectionsConfiguration(Duration.ofSeconds(6), Map.of()),
        readServerConnections(""));
    assertEquals(new ServerConnectionsConfiguration(Duration.ofSeconds(20), Map.of()),
        readServerConnections("server-connections.login-timeout = 20"));
    assertThrows(IllegalArgumentException.class,
        () -> readServerConnections("server-connections.login-timeout = 0"));
  }

  @Test
  void readsShutdownTransfer() throws IOException {
    assertEquals(new ShutdownTransferConfiguration(false, null), readShutdownTransfer(""));
    assertEquals(
        new ShutdownTransferConfiguration(true,
            InetSocketAddress.createUnresolved("play.example.com", 25570)),
        readShutdownTransfer("""
            [shutdown-transfer]
            enabled = true
            address = "play.example.com:25570"
            """));
    assertEquals(new InetSocketAddress("203.0.113.5", 25565),
        readShutdownTransfer("shutdown-transfer.address = \"203.0.113.5\"").address());
  }

  @ParameterizedTest
  @ValueSource(strings = {"play.example.com:0", "play.example.com:70000", "play example", ":25565"})
  void rejectsInvalidShutdownTransferAddress(String address) {
    IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
        () -> readShutdownTransfer("shutdown-transfer.address = \"" + address + "\""));

    assertTrue(exception.getMessage().startsWith("shutdown-transfer.address"),
        exception.getMessage());
  }

  private ShutdownTransferConfiguration readShutdownTransfer(String text) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, text);
    return PearlWireConfiguration.read(path).shutdownTransfer();
  }

  @Test
  void readsServerLinks() throws IOException {
    assertEquals(new ServerLinksConfiguration(List.of()), readServerLinks(""));

    Link website = new Link(null, Component.text("Website", NamedTextColor.RED),
        "https://example.com", Set.of());
    Link bugs = new Link(ServerLink.Type.BUG_REPORT, null, "http://example.com/bugs",
        Set.of("lobby", "survival"));
    Link discord = new Link(null, Component.text("Discord"), "https://discord.example.com",
        Set.of("lobby"));
    ServerLinksConfiguration links = readServerLinks("""
        [server-links.website]
        label = "<red>Website"
        url = "https://example.com"
        [server-links.bugs]
        type = "bug-report"
        url = "http://example.com/bugs"
        servers = ["Lobby", "survival"]
        [server-links.a]
        label = "Discord"
        url = "https://discord.example.com"
        servers = ["lobby"]
        """);
    assertEquals(List.of(website, bugs, discord), links.links());
    assertEquals(List.of(website, bugs), links.forServer("Survival"));
    assertEquals(List.of(website), links.forServer("other"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "label = \"a\"",
      "url = \"https://example.com\"",
      "label = \"a\"\ntype = \"news\"\nurl = \"https://example.com\"",
      "type = \"blog\"\nurl = \"https://example.com\"",
      "label = \"a\"\nurl = \"example.com\"",
      "label = \"a\"\nurl = \"ftp://example.com\"",
      "label = \"a\"\nurl = \"https://exa mple.com\"",
      "label = \"a\"\nurl = \"https://example.com\"\nservers = \"lobby\"",
      "label = \"a\"\nurl = \"https://example.com\"\nserver = [\"lobby\"]",
  })
  void rejectsInvalidServerLinks(String settings) {
    IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
        () -> readServerLinks("[server-links.link]\n" + settings));

    assertTrue(exception.getMessage().startsWith("server-links.link"), exception.getMessage());
  }

  private ServerLinksConfiguration readServerLinks(String text) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, text);
    return PearlWireConfiguration.read(path).serverLinks();
  }

  @Test
  void readsForwardingModes() throws IOException {
    assertEquals(
        Map.of("lobby", PlayerInfoForwarding.LEGACY, "1.8", PlayerInfoForwarding.BUNGEEGUARD),
        readServerConnections("""
            [server-connections.forwarding-modes]
            Lobby = "legacy"
            "1.8" = "BungeeGuard"
            """).forwardingModes());
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "lobby = \"moderm\"",
      "lobby = \"\"",
      "lobby = true",
      "1.8 = \"modern\"",
      "lobby = \"modern\"\nLobby = \"none\"",
  })
  void rejectsInvalidForwardingModes(String setting) {
    IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
        () -> readServerConnections("[server-connections.forwarding-modes]\n" + setting));

    assertTrue(exception.getMessage().startsWith("server-connections.forwarding-modes"),
        exception.getMessage());
  }

  private ServerConnectionsConfiguration readServerConnections(String text) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, text);
    return PearlWireConfiguration.read(path).serverConnections();
  }

  private String readUpdateFolder(String text) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, text);
    return PearlWireConfiguration.read(path).plugins().updateFolder();
  }

  private ServerNotifierConfiguration readServerNotifier(String text) throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, text);
    return PearlWireConfiguration.read(path).serverNotifier();
  }

  private QueueConfiguration readQueue(String text) throws IOException {
    return readQueue(text, Map.of());
  }

  private QueueConfiguration readQueue(String text, Map<String, String> environment)
      throws IOException {
    Path path = this.directory.resolve("pearlwire.toml");
    Files.writeString(path, text);
    return PearlWireConfiguration.read(path, environment).queue();
  }
}
