package com.vulinh.utils;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;

import org.junit.jupiter.api.Test;

class SecureRandomUtilsTest {

  @Test
  void uuidsAreVersionFourIetfVariantAndUnique() {
    var ids = new HashSet<UUID>();

    for (var i = 0; i < 10_000; i++) {
      var id = SecureRandomUtils.randomUuid();

      assertEquals(4, id.version());
      assertEquals(2, id.variant());
      assertEquals(id, UUID.fromString(id.toString()));
      assertTrue(ids.add(id));
    }
  }

  @Test
  void longsStayWithinBounds() {
    for (var i = 0; i < 10_000; i++) {
      var value = SecureRandomUtils.nextLong(1, 4);

      assertTrue(value >= 1 && value < 4, String.valueOf(value));
    }

    assertThrows(IllegalArgumentException.class, () -> SecureRandomUtils.nextLong(5, 5));
  }
}
