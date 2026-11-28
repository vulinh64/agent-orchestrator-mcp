package com.vulinh.data;

import module java.base;

import lombok.Builder;
import lombok.With;

/** An unanswered question as seen by its recipient, including the sender's name and role. */
@Builder
@With
public record PendingQuestion(
    UUID id, UUID from, String fromName, String fromRole, String text, Instant expiresAt) {}
