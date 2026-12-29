/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.plugin.loader;

import org.jetbrains.annotations.ApiStatus;

/**
 * A plugin loader is responsible for creating certain aspects of a plugin before it is created.
 *
 * <p>The goal of the plugin loader is the creation of an expected/dynamic environment for the
 * plugin to load into. This, as of right now, only applies to creating the expected classpath for
 * the plugin, e.g. supplying external libraries to the plugin.</p>
 *
 * <p>A plugin names its loader in {@link com.velocitypowered.api.plugin.Plugin#loader()}, or in the
 * {@code loader} field of a handwritten {@code velocity-plugin.json}. The loader needs a
 * constructor without parameters.</p>
 *
 * <p>It should be noted that this class will be called from a different classloader, this will cause
 * any static values set in this class/any other classes loaded not to persist when the plugin
 * loads. That classloader only sees the plugin jar and the proxy, not the libraries or other
 * plugins.</p>
 */
@ApiStatus.OverrideOnly
public interface PluginLoader {

  /**
   * Called by the proxy to allow plugins to configure the runtime classpath that the plugin is run
   * on. This allows plugin loaders to configure dependencies for the plugin where jars can be
   * downloaded or provided during runtime.
   *
   * <p>If this method throws, the plugin is not loaded.</p>
   *
   * @param classpathBuilder a mutable classpath builder that may be used to register custom runtime
   *                         dependencies for the plugin the loader was registered for
   */
  void classloader(PluginClasspathBuilder classpathBuilder);
}
