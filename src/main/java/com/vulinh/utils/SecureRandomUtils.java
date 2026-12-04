package com.vulinh.utils;

import module java.base;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The application's single source of randomness: agent ids, agent tokens, question ids and run ids
 * all come from one shared {@link SecureRandom}. Use these methods instead of {@code new
 * SecureRandom()} or {@link UUID#randomUUID()} in application code.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SecureRandomUtils {

  // SecureRandom is thread-safe; one instance avoids reseeding and keeps a single entropy source.
  private static final SecureRandom RANDOM = new SecureRandom();

  /** A random (version 4, IETF variant) UUID, as {@link UUID#randomUUID()} produces. */
  public static UUID randomUuid() {
    var bytes = new byte[16];
    RANDOM.nextBytes(bytes);

    bytes[6] = (byte) ((bytes[6] & 0x0f) | 0x40); // version 4
    bytes[8] = (byte) ((bytes[8] & 0x3f) | 0x80); // IETF variant

    var buffer = ByteBuffer.wrap(bytes);

    return new UUID(buffer.getLong(), buffer.getLong());
  }

  /** A random long in {@code [origin, bound)}. */
  public static long nextLong(long origin, long bound) {
    return RANDOM.nextLong(origin, bound);
  }
}
