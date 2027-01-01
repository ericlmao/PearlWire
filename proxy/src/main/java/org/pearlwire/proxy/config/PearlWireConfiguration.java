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
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

/**
 * The settings of {@code pearlwire.toml}. They are separate from Velocity's own settings in
 * {@code velocity.toml}.
 *
 * @param resourcePacks the {@code resource-packs} section
 * @param loadBalancing the {@code load-balancing} section
 * @param queue the {@code queue} section
 * @param serverNotifier the {@code server-notifier} section
 * @param plugins the {@code plugins} section
 * @param floodLimits the {@code flood-limits} section
 * @param serverConnections the {@code server-connections} section
 * @param shutdownTransfer the {@code shutdown-transfer} section
 * @param serverLinks the {@code server-links} section
 */
public record PearlWireConfiguration(ResourcePacks resourcePacks,
    LoadBalancingConfiguration loadBalancing, QueueConfiguration queue,
    ServerNotifierConfiguration serverNotifier, PluginsConfiguration plugins,
    FloodLimitsConfiguration floodLimits, ServerConnectionsConfiguration serverConnections,
    ShutdownTransferConfiguration shutdownTransfer, ServerLinksConfiguration serverLinks) {

  /** Where the proxy reads its configuration from. */
  public static final Path PATH = Path.of("pearlwire.toml");

  private static final String DEFAULT_CONFIG = "default-pearlwire.toml";

  /**
   * Reads the configuration. Creates the file with the default settings if it doesn't exist.
   * Settings that are missing from the file have their default value and are added to it.
   * Environment variables can replace the settings for Redis.
   *
   * @param path the path of the file
   * @return the configuration
   * @throws IOException if the default settings are not in the jar
   * @throws IllegalArgumentException if a setting has an invalid value
   */
  public static PearlWireConfiguration read(Path path) throws IOException {
    return read(path, System.getenv());
  }

  static PearlWireConfiguration read(Path path, Map<String, String> environment)
      throws IOException {
    URL defaults = PearlWireConfiguration.class.getClassLoader().getResource(DEFAULT_CONFIG);
    if (defaults == null) {
      throw new IOException(DEFAULT_CONFIG + " is missing from the jar");
    }

    String defaultText;
    try (InputStream stream = defaults.openStream()) {
      defaultText = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }

    PearlWireConfiguration configuration;
    try (CommentedFileConfig config = CommentedFileConfig.builder(path)
        .defaultData(defaults)
        .preserveInsertionOrder()
        .sync()
        .build()) {
      config.load();
      Config defaultConfig = TomlFormat.instance().createParser().parse(defaultText);
      configuration = new PearlWireConfiguration(ResourcePacks.read(config),
          LoadBalancingConfiguration.read(config),
          QueueConfiguration.read(config, defaultConfig, environment),
          ServerNotifierConfiguration.read(config, defaultConfig),
          PluginsConfiguration.read(config, defaultConfig),
          FloodLimitsConfiguration.read(config, defaultConfig),
          ServerConnectionsConfiguration.read(config, defaultConfig),
          ShutdownTransferConfiguration.read(config, defaultConfig),
          ServerLinksConfiguration.read(config));
    }
    ConfigurationUpdater.update(path, defaultText);
    return configuration;
  }

  /**
   * The {@code resource-packs} section.
   *
   * @param blockDuplicates whether players keep a resource pack when they switch to a server that
   *                        sends the same one
   * @param matchObfuscated whether packs with different hashes are the same if only their
   *                        obfuscation differs
   */
  public record ResourcePacks(boolean blockDuplicates, boolean matchObfuscated) {

    private static ResourcePacks read(Config config) {
      return new ResourcePacks(
          config.getOrElse("resource-packs.block-duplicates", true),
          config.getOrElse("resource-packs.match-obfuscated", true));
    }

    /**
     * Checks if the proxy uses the hashes that servers announce for their obfuscated packs.
     *
     * @return {@code true} if both settings are on
     */
    public boolean usesObfuscatedHashes() {
      return this.blockDuplicates && this.matchObfuscated;
    }
  }
}
