package com.vulinh.data.admin;

import module java.base;

import lombok.Builder;
import lombok.With;

/**
 * Unexpired, unanswered questions per agent: {@code incoming} by recipient, {@code outgoing} by
 * sender. Agents without pending questions are absent.
 */
@Builder
@With
public record PendingCounts(Map<UUID, Integer> incoming, Map<UUID, Integer> outgoing) {

  public PendingCounts {
    incoming = incoming == null ? Map.of() : Map.copyOf(incoming);
    outgoing = outgoing == null ? Map.of() : Map.copyOf(outgoing);
  }
}
