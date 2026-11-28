package com.vulinh.data;

import module java.base;

import lombok.Builder;
import lombok.With;

/** An answer as seen by its author, without echoing the text back. */
@Builder
@With
public record SentAnswer(
    UUID questionId, UUID to, int textLength, Instant createdAt, Instant retainedUntil) {}
