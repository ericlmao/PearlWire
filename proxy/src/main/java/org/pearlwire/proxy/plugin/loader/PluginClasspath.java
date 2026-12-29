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

package org.pearlwire.proxy.plugin.loader;

import java.net.URL;
import java.util.List;

/**
 * The classpath of a plugin.
 *
 * @param pluginUrls the plugin jar, followed by the jars its loader made part of the plugin
 * @param libraries the libraries of the plugin
 */
public record PluginClasspath(List<URL> pluginUrls, PluginLibraries libraries) {

  public PluginClasspath {
    pluginUrls = List.copyOf(pluginUrls);
  }
}
