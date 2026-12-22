package com.vulinh.data.admin;

import module java.base;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Builder;
import lombok.With;

/**
 * An admin event-stream message. Only the fields relevant to {@code type} are set; null fields are
 * omitted. Every event except heartbeats carries the global, monotonic {@code seq}. In question
 * events {@code from} is the sender and {@code to} the recipient. {@code by} is {@code admin} for
 * changes made through the admin API and omitted for changes made by agents or cleanup.
 */
@Builder
@With
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AdminEvent(
    Type type,
    Long seq,
    Instant timestamp,
    UUID runId,
    AgentRef agent,
    Integer removedQuestions,
    UUID questionId,
    AgentRef from,
    AgentRef to,
    Integer textLength,
    String excerpt,
    Boolean truncated,
    Instant expiresAt,
    Instant retainedUntil,
    QuestionStatus status,
    String by) {

  public static final String BY_ADMIN = "admin";

  public enum Type {
    HELLO,
    HEARTBEAT,
    AGENT_REGISTERED,
    AGENT_UNREGISTERED,
    AGENT_EVICTED,
    QUESTION_ASKED,
    QUESTION_ANSWERED,
    QUESTION_CANCELLED,
    QUESTION_EXPIRED;

    /** The SSE event name, e.g. {@code question-asked}. */
    @JsonValue
    public String value() {
      return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
  }
}
