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

package org.pearlwire.proxy.plugin.loader.library;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.pearlwire.api.plugin.loader.library.LibraryStore;

/**
 * Collects the library jars of a plugin. Adapted from Paper's {@code PaperLibraryStore}.
 */
public final class PearlLibraryStore implements LibraryStore {

  private final List<Path> paths = new ArrayList<>();

  @Override
  public void addLibrary(Path library) {
    this.paths.add(library);
  }

  public List<Path> getPaths() {
    return List.copyOf(this.paths);
  }
}
