/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.plugin.ap;

import com.velocitypowered.api.plugin.Plugin;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.MirroredTypeException;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.api.plugin.loader.PluginLoader;

/**
 * Reads the plugin loader of a {@link Plugin} annotation during annotation processing.
 */
public final class PluginLoaderNames {

  private PluginLoaderNames() {
  }

  /**
   * Finds the class name of the loader a plugin uses.
   *
   * @param plugin the annotation to read
   * @param environment the environment of the annotation processor
   * @return the binary name of the loader, or {@code null} if the plugin has none
   */
  public static @Nullable String find(Plugin plugin, ProcessingEnvironment environment) {
    String name;
    try {
      name = plugin.loader().getName();
    } catch (MirroredTypeException e) {
      // The loader is being compiled, so there is no class to load yet, only its type
      TypeElement type = (TypeElement) environment.getTypeUtils().asElement(e.getTypeMirror());
      name = environment.getElementUtils().getBinaryName(type).toString();
    }
    return name.equals(PluginLoader.class.getName()) ? null : name;
  }
}
