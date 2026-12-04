package com.vulinh.data.admin;

import module java.base;

import lombok.Builder;
import lombok.With;

/**
 * Capacity usage, limits and server settings. {@code runId} changes on every server start; {@code
 * seq} is the last admin event sequence reflected in the counts. Durations are in whole seconds.
 */
@Builder
@With
public record AdminStats(
    Instant serverTime,
    long seq,
    UUID runId,
    Instant startedAt,
    Capacity agents,
    QuestionCapacity questions,
    Capacity answers,
    PerSender perSender,
    Limits limits,
    Eviction eviction,
    Mcp mcp) {

  @Builder
  @With
  public record Capacity(int count, int max) {}

  @Builder
  @With
  public record QuestionCapacity(int count, int pending, int answered, int max) {}

  @Builder
  @With
  public record PerSender(int max, int highest) {}

  @Builder
  @With
  public record Limits(int maxTextLength, int excerptLength, int maxNameLength) {}

  @Builder
  @With
  public record Eviction(
      boolean enabled,
      long intervalSeconds,
      long questionTimeoutSeconds,
      long answerRetentionSeconds,
      long agentIdleTimeoutSeconds) {}

  @Builder
  @With
  public record Mcp(String protocol, String endpoint, String toolResultFormat) {}
}
