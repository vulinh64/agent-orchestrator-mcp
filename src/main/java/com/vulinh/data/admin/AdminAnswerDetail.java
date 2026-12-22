package com.vulinh.data.admin;

import module java.base;

import lombok.Builder;
import lombok.With;

@Builder
@With
public record AdminAnswerDetail(
    Instant createdAt, Instant retainedUntil, int textLength, String text) {}
