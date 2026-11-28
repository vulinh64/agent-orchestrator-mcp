package com.vulinh.data;

import module java.base;

import lombok.Builder;
import lombok.With;

/**
 * An answer to one of the caller's questions with a text excerpt. When {@code truncated} is true,
 * fetch the full text with {@code get_answer}.
 */
@Builder
@With
public record AnswerHeader(
    UUID questionId,
    UUID from,
    int textLength,
    String excerpt,
    boolean truncated,
    Instant createdAt,
    Instant retainedUntil) {}
