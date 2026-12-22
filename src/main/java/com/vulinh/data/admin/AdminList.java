package com.vulinh.data.admin;

import module java.base;

import lombok.Builder;
import lombok.With;

/**
 * A list response. {@code serverTime} lets clients compute countdowns without clock skew; {@code
 * seq} is the last admin event sequence reflected in {@code items}.
 */
@Builder
@With
public record AdminList<T>(Instant serverTime, long seq, List<T> items) {

  public AdminList {
    items = items == null ? List.of() : List.copyOf(items);
  }
}
