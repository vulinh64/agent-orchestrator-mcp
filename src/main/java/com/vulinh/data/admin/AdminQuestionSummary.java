package com.vulinh.data.admin;

import module java.base;

import lombok.Builder;
import lombok.With;

/** Admin list entry for a question; {@code answer} is null while the question is pending. */
@Builder
@With
public record AdminQuestionSummary(
    UUID id,
    QuestionStatus status,
    AgentRef from,
    AgentRef to,
    Instant createdAt,
    Instant expiresAt,
    int textLength,
    String excerpt,
    boolean truncated,
    AdminAnswerSummary answer) {}
