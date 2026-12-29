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

package org.pearlwire.proxy.connection.player.resourcepack;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.netty.buffer.ByteBufUtil;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Knows which resource packs have the same content although their hashes differ. Servers that
 * obfuscate their pack send a different file each, and announce the hash from before the
 * obfuscation.
 */
public final class ObfuscatedPackRegistry {

  private static final Pattern SHA1_HASH = Pattern.compile("[0-9a-f]{40}");
  private static final int MAXIMUM_PACKS = 10_000;

  private final Cache<String, String> originalHashes =
      Caffeine.newBuilder().maximumSize(MAXIMUM_PACKS).build();

  /**
   * Remembers the original hash of an obfuscated pack.
   *
   * @param obfuscatedHash the hex SHA-1 hash of the file that players download
   * @param originalHash the hex SHA-1 hash of the pack before it was obfuscated
   * @throws IllegalArgumentException if one of them is not a SHA-1 hash
   */
  public void register(String obfuscatedHash, String originalHash) {
    this.originalHashes.put(normalize(obfuscatedHash), normalize(originalHash));
  }

  /**
   * Checks if two packs have the same content.
   *
   * @param first the hash of the first pack, {@code null} if it has none
   * @param second the hash of the second pack, {@code null} if it has none
   * @return {@code true} if both hashes are known and belong to the same content
   */
  public boolean isSameContent(byte @Nullable [] first, byte @Nullable [] second) {
    if (first == null || second == null) {
      return false;
    }
    return Arrays.equals(first, second) || originalHash(first).equals(originalHash(second));
  }

  private String originalHash(byte[] hash) {
    String hex = ByteBufUtil.hexDump(hash);
    String original = this.originalHashes.getIfPresent(hex);
    return original == null ? hex : original;
  }

  private static String normalize(String hash) {
    String normalized = hash.toLowerCase(Locale.ROOT);
    if (!SHA1_HASH.matcher(normalized).matches()) {
      throw new IllegalArgumentException("Not a SHA-1 hash");
    }
    return normalized;
  }
}
