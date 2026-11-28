package com.vulinh.data;

import module java.base;

import lombok.Builder;
import lombok.With;

/**
 * An unanswered question addressed to the caller with a text excerpt. When {@code truncated} is
 * true, fetch the full text with {@code get_question}.
 */
@Builder
@With
public record QuestionHeader(
    UUID id,
    UUID from,
    String fromName,
    String fromRole,
    int textLength,
    String excerpt,
    boolean truncated,
    Instant createdAt,
    Instant expiresAt) {}
