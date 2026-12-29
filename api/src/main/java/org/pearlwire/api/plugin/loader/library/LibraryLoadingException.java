/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.plugin.loader.library;

/**
 * Indicates that an exception has occurred while loading a library.
 */
public class LibraryLoadingException extends RuntimeException {

  /**
   * Creates a new library loading exception.
   *
   * @param message the detail message
   */
  public LibraryLoadingException(String message) {
    super(message);
  }

  /**
   * Creates a new library loading exception with a cause.
   *
   * @param message the detail message
   * @param cause the cause
   */
  public LibraryLoadingException(String message, Exception cause) {
    super(message, cause);
  }
}
