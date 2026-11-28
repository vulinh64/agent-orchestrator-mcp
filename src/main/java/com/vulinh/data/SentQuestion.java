package com.vulinh.data;

import module java.base;

import lombok.Builder;
import lombok.With;

/** A question as seen by its sender, without echoing the text back. */
@Builder
@With
public record SentQuestion(
    UUID id, UUID requestId, UUID to, int textLength, Instant createdAt, Instant expiresAt) {}
