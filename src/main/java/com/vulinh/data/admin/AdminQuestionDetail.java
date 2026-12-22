package com.vulinh.data.admin;

import module java.base;

import lombok.Builder;
import lombok.With;

/** A question with its full text and the full answer text, if answered. */
@Builder
@With
public record AdminQuestionDetail(
    UUID id,
    QuestionStatus status,
    AgentRef from,
    AgentRef to,
    Instant createdAt,
    Instant expiresAt,
    int textLength,
    String text,
    AdminAnswerDetail answer) {}
